/**
 * Strictly allowlisted event dispatch handlers.
 * Every recipient, actor name, target, and payload is derived exclusively from verified
 * Firestore documents — NEVER from client-supplied recipientUid, token, title, or body.
 */

import { assertSafeId } from "./firestoreRest.js";
import {
  deliverVerifiedNotification,
  deterministicDedupeKey,
  sanitizeDisplayName,
  truncate,
} from "./notificationCore.js";

const FORBIDDEN_CLIENT_KEYS = new Set([
  "recipientUid",
  "recipientId",
  "token",
  "fcmToken",
  "tokens",
  "title",
  "body",
  "message",
  "collection",
  "path",
]);

// Cloudflare Workers Free caps subrequests at 50 per invocation.
// Bound attendee fan-out safely so a single event update/cancel never trips the limit.
const MAX_EVENT_FANOUT_PER_REQUEST = 10;

export class ValidationError extends Error {
  constructor(message, status = 400) {
    super(message);
    this.name = "ValidationError";
    this.status = status;
  }
}

export const SUPPORTED_EVENT_TYPES = new Set([
  "CHAT_MESSAGE",
  "EVENT_JOIN",
  "EVENT_LEAVE",
  "EVENT_RSVP_STATUS",
  "EVENT_UPDATED",
  "EVENT_CANCELLED",
  "EVENT_COMPLETED",
  "EVENT_INVITATION",
  "EVENT_INVITATION_RESPONSE",
  "EVENT_COMMENT",
  "MEETUP_REQUEST",
  "MEETUP_STATUS",
  "FRIENDSHIP_VERIFIED",
  "POST_LIKE",
  "SAFETY_REPORT_ACK",
]);

function validateRequestShape(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    throw new ValidationError("Request body must be a JSON object", 400);
  }
  for (const key of Object.keys(body)) {
    if (FORBIDDEN_CLIENT_KEYS.has(key)) {
      throw new ValidationError(`Disallowed request field: ${key}`, 400);
    }
  }
  const eventType = typeof body.eventType === "string" ? body.eventType.trim().toUpperCase() : "";
  if (!SUPPORTED_EVENT_TYPES.has(eventType)) {
    throw new ValidationError("Unsupported eventType", 400);
  }
  const sourceIds =
    body.sourceIds && typeof body.sourceIds === "object" && !Array.isArray(body.sourceIds)
      ? body.sourceIds
      : {};
  for (const key of Object.keys(sourceIds)) {
    if (FORBIDDEN_CLIENT_KEYS.has(key)) {
      throw new ValidationError(`Disallowed sourceIds field: ${key}`, 400);
    }
  }
  const idempotencyKey =
    typeof body.idempotencyKey === "string" ? body.idempotencyKey.trim() : "";
  if (idempotencyKey && !/^[a-zA-Z0-9_:-]{1,128}$/.test(idempotencyKey)) {
    throw new ValidationError("Invalid idempotencyKey format", 400);
  }
  return { eventType, sourceIds, idempotencyKey };
}

async function getDisplayName(firestore, uid, fallback = "AirMate member") {
  if (!uid) return fallback;
  try {
    const pub = await firestore.getPublicProfile(uid);
    if (pub && pub.data && pub.data.displayName) {
      return sanitizeDisplayName(pub.data.displayName, fallback);
    }
  } catch {
    // Non-fatal fallback
  }
  return fallback;
}

function summarizeOutcomes(outcomes) {
  const retryable = outcomes.some((o) => o && o.retryable === true);
  return {
    count: outcomes.length,
    retryable,
    outcomes: outcomes.map((o) => ({
      status: o.status,
      dedupeKey: o.dedupeKey,
      ...(typeof o.tokenCount === "number" ? { tokenCount: o.tokenCount } : {}),
      ...(o.notificationWritten === true ? { notificationWritten: true } : {}),
      ...(o.prunedTokenCount ? { prunedTokenCount: o.prunedTokenCount } : {}),
      ...(Array.isArray(o.errorCodes) && o.errorCodes.length > 0
        ? { errorCodes: o.errorCodes }
        : {}),
    })),
  };
}

export async function handleDispatchEvent({
  authUid,
  body,
  firestore,
  projectId,
  accessToken,
  fetchFn = fetch,
  nowProvider = () => new Date(),
}) {
  const { eventType, sourceIds, idempotencyKey } = validateRequestShape(body);

  const deliver = (event) =>
    deliverVerifiedNotification({
      firestore,
      projectId,
      accessToken,
      event,
      fetchFn,
      nowProvider,
    });

  switch (eventType) {
    case "CHAT_MESSAGE": {
      const conversationId = assertSafeId(sourceIds.conversationId, "conversationId");
      const messageId = assertSafeId(sourceIds.messageId, "messageId");

      const [conv, msg] = await Promise.all([
        firestore.getConversation(conversationId),
        firestore.getMessage(conversationId, messageId),
      ]);
      if (!conv || !msg) throw new ValidationError("Conversation or message not found", 404);

      const participants = Array.isArray(conv.data.participantUids)
        ? conv.data.participantUids.filter((u) => typeof u === "string")
        : [];
      if (!participants.includes(authUid)) {
        throw new ValidationError("Caller is not a conversation participant", 403);
      }
      if (msg.data.senderId !== authUid) {
        throw new ValidationError("Caller is not the message sender", 403);
      }
      if (msg.data.conversationId !== conversationId) {
        throw new ValidationError("Message conversation mismatch", 400);
      }

      const recipients = [...new Set(participants.filter((uid) => uid !== authUid))].slice(0, 10);
      if (recipients.length === 0) return summarizeOutcomes([]);

      const senderName = await getDisplayName(firestore, authUid, "AirMate member");
      const outcomes = await Promise.all(
        recipients.map(async (recipientId) =>
          deliver({
            recipientId,
            actorId: authUid,
            actorName: senderName,
            type: "MESSAGE",
            category: "CHAT_MESSAGE",
            title: senderName,
            body: "Sent you a message",
            targetType: "CONVERSATION",
            targetId: conversationId,
            secondaryId: messageId,
            dedupeKey: await deterministicDedupeKey(["MESSAGE", conversationId, messageId, recipientId]),
          })
        )
      );
      return summarizeOutcomes(outcomes);
    }

    case "EVENT_JOIN": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const [ev, att] = await Promise.all([
        firestore.getEvent(eventId),
        firestore.getEventAttendee(eventId, authUid),
      ]);
      if (!ev || !att) throw new ValidationError("Event or attendee record not found", 404);
      if (att.data.userId !== authUid) {
        throw new ValidationError("Caller does not match attendee record", 403);
      }
      const status = String(att.data.status || "").toUpperCase();
      if (status !== "APPROVED" && status !== "REQUESTED") {
        throw new ValidationError("Attendee record is not a join or request", 400);
      }
      const hostId = ev.data.hostId;
      if (!hostId || hostId === authUid) return summarizeOutcomes([]);

      const attendeeName = sanitizeDisplayName(
        att.data.displayName,
        await getDisplayName(firestore, authUid)
      );
      const eventTitle = truncate(ev.data.title || "your event", 60);
      const isRequest = status === "REQUESTED";
      const outcome = await deliver({
        recipientId: hostId,
        actorId: authUid,
        actorName: attendeeName,
        type: "EVENT",
        category: isRequest ? "EVENT_RSVP_REQUEST" : "EVENT_JOIN",
        title: isRequest ? "New RSVP request" : "New attendee joined",
        body: isRequest
          ? `${attendeeName} requested to join ${eventTitle}.`
          : `${attendeeName} joined ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: authUid,
        dedupeKey: await deterministicDedupeKey([
          "EVENT_JOIN",
          eventId,
          authUid,
          status,
          idempotencyKey || att.updateTime || "",
        ]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "EVENT_LEAVE": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const [ev, att] = await Promise.all([
        firestore.getEvent(eventId),
        firestore.getEventAttendee(eventId, authUid),
      ]);
      if (!ev) throw new ValidationError("Event not found", 404);
      if (att) {
        throw new ValidationError("Attendee record still exists; leave not completed", 409);
      }
      const hostId = ev.data.hostId;
      if (!hostId || hostId === authUid) return summarizeOutcomes([]);

      const actorName = await getDisplayName(firestore, authUid);
      const eventTitle = truncate(ev.data.title || "your event", 60);
      const hourBucket = Math.floor(nowProvider().getTime() / 3_600_000);
      const outcome = await deliver({
        recipientId: hostId,
        actorId: authUid,
        actorName,
        type: "EVENT",
        category: "EVENT_LEAVE",
        title: "Attendee left event",
        body: `${actorName} left ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: authUid,
        dedupeKey: await deterministicDedupeKey([
          "EVENT_LEAVE",
          eventId,
          authUid,
          idempotencyKey || String(hourBucket),
        ]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "EVENT_RSVP_STATUS": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const attendeeUid = assertSafeId(sourceIds.attendeeUid, "attendeeUid");
      const [ev, att] = await Promise.all([
        firestore.getEvent(eventId),
        firestore.getEventAttendee(eventId, attendeeUid),
      ]);
      if (!ev || !att) throw new ValidationError("Event or attendee record not found", 404);
      if (ev.data.hostId !== authUid) {
        throw new ValidationError("Only the event host can send RSVP status notifications", 403);
      }
      const status = String(att.data.status || "").toUpperCase();
      if (status !== "APPROVED" && status !== "DECLINED") {
        throw new ValidationError("RSVP status must be APPROVED or DECLINED", 400);
      }
      if (attendeeUid === authUid) return summarizeOutcomes([]);

      const hostName = sanitizeDisplayName(ev.data.hostName, await getDisplayName(firestore, authUid, "Host"));
      const eventTitle = truncate(ev.data.title || "the event", 60);
      const approved = status === "APPROVED";
      const outcome = await deliver({
        recipientId: attendeeUid,
        actorId: authUid,
        actorName: hostName,
        type: "EVENT",
        category: approved ? "EVENT_RSVP_APPROVED" : "EVENT_RSVP_DECLINED",
        title: approved ? "RSVP approved" : "RSVP declined",
        body: approved
          ? `You're in for ${eventTitle}.`
          : `Your request to join ${eventTitle} was declined.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: status,
        dedupeKey: await deterministicDedupeKey([
          "EVENT_RSVP_STATUS",
          eventId,
          attendeeUid,
          status,
          idempotencyKey || att.updateTime || "",
        ]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "EVENT_UPDATED":
    case "EVENT_CANCELLED":
    case "EVENT_COMPLETED": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const ev = await firestore.getEvent(eventId);
      if (!ev) throw new ValidationError("Event not found", 404);
      if (ev.data.hostId !== authUid) {
        throw new ValidationError("Only the event host can notify attendees", 403);
      }
      const isCancelled = eventType === "EVENT_CANCELLED";
      const isCompleted = eventType === "EVENT_COMPLETED";
      if (isCancelled && ev.data.status !== "CANCELLED") {
        throw new ValidationError("Event is not cancelled in Firestore", 409);
      }
      if (isCompleted && ev.data.status !== "COMPLETED") {
        throw new ValidationError("Event is not completed in Firestore", 409);
      }
      if (!isCancelled && !isCompleted && ev.data.status === "CANCELLED") {
        throw new ValidationError("Use EVENT_CANCELLED for cancelled events", 409);
      }
      if (!isCancelled && !isCompleted && ev.data.status === "COMPLETED") {
        throw new ValidationError("Use EVENT_COMPLETED for completed events", 409);
      }

      const attendees = await firestore.listApprovedEventAttendees(eventId, MAX_EVENT_FANOUT_PER_REQUEST + 1);
      const recipients = attendees
        .map((a) => a.id)
        .filter((uid) => uid && uid !== authUid)
        .slice(0, MAX_EVENT_FANOUT_PER_REQUEST);
      if (recipients.length === 0) return summarizeOutcomes([]);

      const hostName = sanitizeDisplayName(ev.data.hostName, await getDisplayName(firestore, authUid, "Host"));
      const eventTitle = truncate(ev.data.title || "Event", 60);
      const category = isCancelled
        ? "EVENT_CANCELLED"
        : isCompleted
          ? "EVENT_COMPLETED"
          : "EVENT_UPDATED";
      const title = isCancelled
        ? "Event cancelled"
        : isCompleted
          ? "Event completed"
          : "Event updated";
      const bodyText = isCancelled
        ? `${eventTitle} was cancelled by the host.`
        : isCompleted
          ? `${eventTitle} has ended. Open the event to share a memory.`
          : `${eventTitle} details were updated. Check the latest time and spot.`;
      const secondaryId = isCancelled ? "CANCELLED" : isCompleted ? "COMPLETED" : "UPDATED";
      const versionToken = isCancelled
        ? "CANCELLED"
        : isCompleted
          ? "COMPLETED"
          : idempotencyKey || ev.updateTime || "UPDATED";

      // Sequential fan-out keeps Workers Free concurrent subrequests well within budget.
      const outcomes = [];
      for (const recipientId of recipients) {
        const res = await deliver({
          recipientId,
          actorId: authUid,
          actorName: hostName,
          type: "EVENT",
          category,
          title,
          body: bodyText,
          targetType: "EVENT",
          targetId: eventId,
          secondaryId,
          dedupeKey: await deterministicDedupeKey([eventType, eventId, recipientId, versionToken]),
        });
        outcomes.push(res);
      }
      return summarizeOutcomes(outcomes);
    }

    case "EVENT_INVITATION": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const inviteeUid = assertSafeId(sourceIds.inviteeUid, "inviteeUid");
      const invId = `${eventId}_${inviteeUid}`;
      const inv = await firestore.getEventInvitation(invId);
      if (!inv) throw new ValidationError("Event invitation not found", 404);
      if (inv.data.hostId !== authUid) {
        throw new ValidationError("Only the inviting host can dispatch this alert", 403);
      }
      if (inv.data.status !== "PENDING") {
        throw new ValidationError("Invitation is no longer pending", 409);
      }
      const hostName = sanitizeDisplayName(inv.data.hostName, await getDisplayName(firestore, authUid, "Host"));
      const eventTitle = truncate(inv.data.eventTitle || "a private event", 60);
      const outcome = await deliver({
        recipientId: inviteeUid,
        actorId: authUid,
        actorName: hostName,
        type: "EVENT",
        category: "EVENT_INVITATION",
        title: "Event invitation",
        body: `${hostName} invited you to ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: inviteeUid,
        dedupeKey: await deterministicDedupeKey(["EVENT_INVITATION", invId, idempotencyKey || inv.updateTime || ""]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "EVENT_INVITATION_RESPONSE": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const invId = `${eventId}_${authUid}`;
      const inv = await firestore.getEventInvitation(invId);
      if (!inv) throw new ValidationError("Event invitation not found", 404);
      if (inv.data.inviteeId !== authUid) {
        throw new ValidationError("Caller does not match invitee", 403);
      }
      const status = String(inv.data.status || "").toUpperCase();
      if (status !== "ACCEPTED" && status !== "DECLINED") {
        throw new ValidationError("Invitation has not been responded to", 409);
      }
      const guestName = await getDisplayName(firestore, authUid);
      const eventTitle = truncate(inv.data.eventTitle || "your event", 60);
      const accepted = status === "ACCEPTED";
      const outcome = await deliver({
        recipientId: inv.data.hostId,
        actorId: authUid,
        actorName: guestName,
        type: "EVENT",
        category: accepted ? "EVENT_INVITATION_ACCEPTED" : "EVENT_INVITATION_DECLINED",
        title: accepted ? "Invitation accepted" : "Invitation declined",
        body: accepted
          ? `${guestName} accepted your invite to ${eventTitle}.`
          : `${guestName} declined your invite to ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: status,
        dedupeKey: await deterministicDedupeKey(["EVENT_INVITATION_RESPONSE", invId, status]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "EVENT_COMMENT": {
      const eventId = assertSafeId(sourceIds.eventId, "eventId");
      const commentId = assertSafeId(sourceIds.commentId, "commentId");
      const [ev, comment] = await Promise.all([
        firestore.getEvent(eventId),
        firestore.getEventComment(eventId, commentId),
      ]);
      if (!ev || !comment) throw new ValidationError("Event or comment not found", 404);
      if (comment.data.authorId !== authUid) {
        throw new ValidationError("Caller is not the comment author", 403);
      }
      const hostId = ev.data.hostId;
      if (!hostId || hostId === authUid) return summarizeOutcomes([]);

      const authorName = sanitizeDisplayName(comment.data.authorName, await getDisplayName(firestore, authUid));
      const eventTitle = truncate(ev.data.title || "your event", 60);
      const outcome = await deliver({
        recipientId: hostId,
        actorId: authUid,
        actorName: authorName,
        type: "EVENT",
        category: "EVENT_COMMENT",
        title: "New event note",
        body: `${authorName} posted on ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: commentId,
        dedupeKey: await deterministicDedupeKey(["EVENT_COMMENT", eventId, commentId, hostId]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "MEETUP_REQUEST": {
      const meetingId = assertSafeId(sourceIds.meetingId, "meetingId");
      const meeting = await firestore.getMeeting(meetingId);
      if (!meeting) throw new ValidationError("Meetup request not found", 404);
      if (meeting.data.requesterId !== authUid) {
        throw new ValidationError("Caller is not the meetup requester", 403);
      }
      if (meeting.data.status !== "PENDING") {
        throw new ValidationError("Meetup is not in PENDING status", 409);
      }
      const requesterName = sanitizeDisplayName(
        meeting.data.requesterName,
        await getDisplayName(firestore, authUid)
      );
      const title = truncate(meeting.data.title || "Meetup", 60);
      const outcome = await deliver({
        recipientId: meeting.data.hostId,
        actorId: authUid,
        actorName: requesterName,
        type: "MEETUP",
        category: "MEETUP_REQUEST",
        title: "New meetup request",
        body: `${requesterName} wants to meet for ${title}.`,
        targetType: "MEETING",
        targetId: meetingId,
        secondaryId: "PENDING",
        dedupeKey: await deterministicDedupeKey(["MEETUP_REQUEST", meetingId, meeting.data.hostId]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "MEETUP_STATUS": {
      const meetingId = assertSafeId(sourceIds.meetingId, "meetingId");
      const meeting = await firestore.getMeeting(meetingId);
      if (!meeting) throw new ValidationError("Meetup not found", 404);
      const { requesterId, hostId, status } = meeting.data;
      if (authUid !== requesterId && authUid !== hostId) {
        throw new ValidationError("Caller is not a meetup participant", 403);
      }
      const upperStatus = String(status || "").toUpperCase();
      if (
        !["ACCEPTED", "DECLINED", "IN_PROGRESS", "CANCELLED", "EXPIRED", "COMPLETED"].includes(
          upperStatus
        )
      ) {
        throw new ValidationError("Unsupported meetup status transition", 409);
      }
      if ((upperStatus === "ACCEPTED" || upperStatus === "DECLINED") && authUid !== hostId) {
        throw new ValidationError("Only the host can notify accepted/declined status", 403);
      }

      const recipientId = authUid === hostId ? requesterId : hostId;
      const actorName =
        authUid === hostId
          ? sanitizeDisplayName(meeting.data.hostName, await getDisplayName(firestore, authUid))
          : sanitizeDisplayName(meeting.data.requesterName, await getDisplayName(firestore, authUid));
      const title = truncate(meeting.data.title || "Meetup", 60);

      const copyMap = {
        ACCEPTED: { title: "Meetup accepted", body: `${actorName} accepted ${title}.` },
        DECLINED: { title: "Meetup declined", body: `${actorName} declined ${title}.` },
        IN_PROGRESS: { title: "Meetup started", body: `${actorName} marked ${title} in progress.` },
        CANCELLED: { title: "Meetup cancelled", body: `${actorName} cancelled ${title}.` },
        EXPIRED: { title: "Meetup expired", body: `${title} has expired.` },
        COMPLETED: { title: "Meetup completed", body: `${title} is now marked completed.` },
      };
      const copy = copyMap[upperStatus];
      const outcome = await deliver({
        recipientId,
        actorId: authUid,
        actorName,
        type: "MEETUP",
        category: `MEETUP_${upperStatus}`,
        title: copy.title,
        body: copy.body,
        targetType: "MEETING",
        targetId: meetingId,
        secondaryId: upperStatus,
        dedupeKey: await deterministicDedupeKey(["MEETUP_STATUS", meetingId, upperStatus, recipientId]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "FRIENDSHIP_VERIFIED": {
      const friendshipId = assertSafeId(sourceIds.friendshipId, "friendshipId");
      const friendship = await firestore.getFriendship(friendshipId);
      if (!friendship) throw new ValidationError("Friendship not found", 404);
      const data = friendship.data;
      const participants = Array.isArray(data.participantUids) ? data.participantUids : [];
      if (data.status !== "VERIFIED" || participants.length !== 2 || !participants.includes(authUid)) {
        throw new ValidationError("Friendship is not verified for caller", 403);
      }
      if (!data.sourceMeetingId) {
        throw new ValidationError("Friendship missing sourceMeetingId", 409);
      }
      const sourceMeeting = await firestore.getMeeting(data.sourceMeetingId);
      if (
        !sourceMeeting ||
        sourceMeeting.data.status !== "COMPLETED" ||
        sourceMeeting.data.requesterConfirmedCompleted !== true ||
        sourceMeeting.data.hostConfirmedCompleted !== true
      ) {
        throw new ValidationError("Mutual meetup completion not verified", 409);
      }

      const [uidA, uidB] = participants;
      const nameA =
        uidA === data.requesterId
          ? sanitizeDisplayName(data.requesterName, await getDisplayName(firestore, uidA))
          : sanitizeDisplayName(data.recipientName, await getDisplayName(firestore, uidA));
      const nameB =
        uidB === data.requesterId
          ? sanitizeDisplayName(data.requesterName, await getDisplayName(firestore, uidB))
          : sanitizeDisplayName(data.recipientName, await getDisplayName(firestore, uidB));

      const outcomes = await Promise.all([
        deliver({
          recipientId: uidA,
          actorId: uidB,
          actorName: nameB,
          type: "FRIEND",
          category: "FRIENDSHIP_VERIFIED",
          title: "New verified friend",
          body: `You and ${nameB} are now verified friends on AirMate.`,
          targetType: "FRIENDSHIP",
          targetId: friendshipId,
          secondaryId: data.sourceMeetingId,
          dedupeKey: await deterministicDedupeKey(["FRIENDSHIP_VERIFIED", friendshipId, uidA]),
        }),
        deliver({
          recipientId: uidB,
          actorId: uidA,
          actorName: nameA,
          type: "FRIEND",
          category: "FRIENDSHIP_VERIFIED",
          title: "New verified friend",
          body: `You and ${nameA} are now verified friends on AirMate.`,
          targetType: "FRIENDSHIP",
          targetId: friendshipId,
          secondaryId: data.sourceMeetingId,
          dedupeKey: await deterministicDedupeKey(["FRIENDSHIP_VERIFIED", friendshipId, uidB]),
        }),
      ]);
      return summarizeOutcomes(outcomes);
    }

    case "POST_LIKE": {
      const postId = assertSafeId(sourceIds.postId, "postId");
      const [post, like] = await Promise.all([
        firestore.getPost(postId),
        firestore.getPostLike(postId, authUid),
      ]);
      if (!post || !like) throw new ValidationError("Post or like record not found", 404);
      if (like.data.userId !== authUid) {
        throw new ValidationError("Caller does not match like record", 403);
      }
      const authorId = post.data.authorId;
      if (!authorId || authorId === authUid) return summarizeOutcomes([]);

      const likerName = await getDisplayName(firestore, authUid);
      const outcome = await deliver({
        recipientId: authorId,
        actorId: authUid,
        actorName: likerName,
        type: "FEED",
        category: "POST_LIKE",
        title: "New like on your post",
        body: `${likerName} liked your post.`,
        targetType: "POST",
        targetId: postId,
        secondaryId: authUid,
        dedupeKey: await deterministicDedupeKey(["POST_LIKE", postId, authUid, authorId]),
      });
      return summarizeOutcomes([outcome]);
    }

    case "SAFETY_REPORT_ACK": {
      const reportId = assertSafeId(sourceIds.reportId, "reportId");
      const report = await firestore.getReport(reportId);
      if (!report) throw new ValidationError("Report not found", 404);
      if (report.data.reporterId !== authUid) {
        throw new ValidationError("Caller is not the reporter", 403);
      }
      // Strictly non-confidential confirmation: never include report reason or targetId details.
      const outcome = await deliver({
        recipientId: authUid,
        actorId: null,
        actorName: "AirMate Safety",
        type: "SAFETY",
        category: "SAFETY_UPDATE",
        title: "Safety report received",
        body: "Thanks for helping keep AirMate safe. We received your report for review.",
        targetType: "SETTINGS",
        targetId: reportId,
        dedupeKey: await deterministicDedupeKey(["SAFETY_REPORT_ACK", reportId, authUid]),
        allowSelf: true,
        skipBlockCheck: true,
      });
      return summarizeOutcomes([outcome]);
    }

    default:
      throw new ValidationError("Unsupported eventType", 400);
  }
}

export { MAX_EVENT_FANOUT_PER_REQUEST };
