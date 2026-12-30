"use strict";

const {
  deliverNotification,
  deterministicDedupeKey,
  sanitizeDisplayName,
  truncate,
} = require("./notificationCore");
const { isSafeId, MAX_EVENT_FANOUT_PER_REQUEST } = require("./config");

const FORBIDDEN_CLIENT_KEYS = new Set([
  "recipientId",
  "recipientIds",
  "title",
  "body",
  "tokens",
  "fcmToken",
  "fcmTokens",
  "actorId",
  "actorName",
  "type",
  "category",
  "dedupeKey",
]);

const ALLOWED_EVENT_TYPES = new Set([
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

class DispatchError extends Error {
  constructor(message, status = 400, errorCode = "DISPATCH_ERROR") {
    super(message);
    this.name = "DispatchError";
    this.status = status;
    this.errorCode = errorCode;
  }
}

function assertCleanPayload(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    throw new DispatchError("Invalid JSON request body", 400, "INVALID_BODY");
  }
  for (const key of Object.keys(body)) {
    if (FORBIDDEN_CLIENT_KEYS.has(key)) {
      throw new DispatchError(`Forbidden field '${key}' in request`, 400, "FORBIDDEN_FIELD");
    }
  }
  if (!body.sourceIds || typeof body.sourceIds !== "object" || Array.isArray(body.sourceIds)) {
    throw new DispatchError("Missing sourceIds object", 400, "MISSING_SOURCE_IDS");
  }
  for (const key of Object.keys(body.sourceIds)) {
    if (FORBIDDEN_CLIENT_KEYS.has(key)) {
      throw new DispatchError(`Forbidden field '${key}' in sourceIds`, 400, "FORBIDDEN_FIELD");
    }
  }
  const eventType = String(body.eventType || "").trim().toUpperCase();
  if (!ALLOWED_EVENT_TYPES.has(eventType)) {
    throw new DispatchError("Unsupported eventType", 400, "UNSUPPORTED_EVENT_TYPE");
  }
  return eventType;
}

function requireSafeId(sourceIds, key) {
  const val = typeof sourceIds[key] === "string" ? sourceIds[key].trim() : "";
  if (!isSafeId(val)) {
    throw new DispatchError(`Missing or invalid sourceIds.${key}`, 400, "INVALID_SOURCE_ID");
  }
  return val;
}

async function getDisplayName(db, uid, fallback = "Someone") {
  if (!uid || !isSafeId(uid)) return fallback;
  try {
    const pub = await db.collection("publicProfiles").doc(uid).get();
    if (pub.exists && pub.data() && pub.data().displayName) {
      return sanitizeDisplayName(pub.data().displayName, fallback);
    }
    const priv = await db.collection("users").doc(uid).get();
    if (priv.exists && priv.data() && priv.data().displayName) {
      return sanitizeDisplayName(priv.data().displayName, fallback);
    }
  } catch {
    // Fall back safely without leaking lookup errors.
  }
  return fallback;
}

async function loadDoc(db, collection, id) {
  const snap = await db.collection(collection).doc(id).get();
  return snap && snap.exists ? { id: snap.id || id, data: snap.data() || {} } : null;
}

async function loadSubDoc(db, collection, id, sub, subId) {
  const snap = await db.collection(collection).doc(id).collection(sub).doc(subId).get();
  return snap && snap.exists ? { id: snap.id || subId, data: snap.data() || {} } : null;
}

/**
 * Resolves a validated client dispatch trigger against authoritative Firestore records.
 * Returns { events: Array<NotificationEvent>, skipBlockCheck?: boolean }.
 */
async function resolveDispatchEvents({
  eventType,
  sourceIds,
  authUid,
  db,
  maxEventFanout = MAX_EVENT_FANOUT_PER_REQUEST,
}) {
  switch (eventType) {
    case "CHAT_MESSAGE": {
      const conversationId = requireSafeId(sourceIds, "conversationId");
      const messageId = requireSafeId(sourceIds, "messageId");
      const conv = await loadDoc(db, "conversations", conversationId);
      const msg = await loadSubDoc(db, "conversations", conversationId, "messages", messageId);
      if (!conv || !msg) throw new DispatchError("Conversation or message not found", 404, "NOT_FOUND");
      const participants = Array.isArray(conv.data.participantUids) ? conv.data.participantUids : [];
      if (!participants.includes(authUid)) {
        throw new DispatchError("Caller is not a conversation participant", 403, "FORBIDDEN");
      }
      if (msg.data.senderId !== authUid) {
        throw new DispatchError("Caller is not the message sender", 403, "FORBIDDEN");
      }
      const senderName = await getDisplayName(db, authUid, "AirMate member");
      const recipients = participants.filter((uid) => typeof uid === "string" && isSafeId(uid) && uid !== authUid);
      return {
        events: recipients.map((recipientId) => ({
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
          dedupeKey: deterministicDedupeKey(["MESSAGE", conversationId, messageId, recipientId]),
        })),
      };
    }

    case "EVENT_JOIN": {
      const eventId = requireSafeId(sourceIds, "eventId");
      const ev = await loadDoc(db, "events", eventId);
      const att = await loadSubDoc(db, "events", eventId, "attendees", authUid);
      if (!ev || !att) throw new DispatchError("Event or attendee record not found", 404, "NOT_FOUND");
      const hostId = ev.data.hostId;
      if (!hostId || hostId === authUid) return { events: [] };
      const status = String(att.data.status || "APPROVED").toUpperCase();
      if (status !== "APPROVED" && status !== "REQUESTED") return { events: [] };
      const isRequest = status === "REQUESTED";
      const attendeeName = sanitizeDisplayName(att.data.displayName, await getDisplayName(db, authUid));
      const eventTitle = truncate(ev.data.title || "your event", 60);
      return {
        events: [
          {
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
            dedupeKey: deterministicDedupeKey(["EVENT_ATTENDEE_CREATE", eventId, authUid, status]),
          },
        ],
      };
    }

    case "EVENT_LEAVE": {
      const eventId = requireSafeId(sourceIds, "eventId");
      const ev = await loadDoc(db, "events", eventId);
      if (!ev) throw new DispatchError("Event not found", 404, "NOT_FOUND");
      const att = await loadSubDoc(db, "events", eventId, "attendees", authUid);
      if (att) {
        throw new DispatchError("Caller is still listed as an attendee", 409, "INVALID_STATE");
      }
      const hostId = ev.data.hostId;
      if (!hostId || hostId === authUid) return { events: [] };
      const attendeeName = await getDisplayName(db, authUid);
      const eventTitle = truncate(ev.data.title || "your event", 60);
      const leaveToken = typeof sourceIds.actionId === "string" && isSafeId(sourceIds.actionId)
        ? sourceIds.actionId
        : "LEAVE";
      return {
        events: [
          {
            recipientId: hostId,
            actorId: authUid,
            actorName: attendeeName,
            type: "EVENT",
            category: "EVENT_LEAVE",
            title: "Attendee left event",
            body: `${attendeeName} left ${eventTitle}.`,
            targetType: "EVENT",
            targetId: eventId,
            secondaryId: authUid,
            dedupeKey: deterministicDedupeKey(["EVENT_ATTENDEE_LEAVE", eventId, authUid, leaveToken]),
          },
        ],
      };
    }

    case "EVENT_RSVP_STATUS": {
      const eventId = requireSafeId(sourceIds, "eventId");
      const attendeeId = requireSafeId(sourceIds, "attendeeId");
      const ev = await loadDoc(db, "events", eventId);
      const att = await loadSubDoc(db, "events", eventId, "attendees", attendeeId);
      if (!ev || !att) throw new DispatchError("Event or attendee record not found", 404, "NOT_FOUND");
      if (ev.data.hostId !== authUid) {
        throw new DispatchError("Only the host can dispatch RSVP decisions", 403, "FORBIDDEN");
      }
      const status = String(att.data.status || "").toUpperCase();
      if (status !== "APPROVED" && status !== "DECLINED") return { events: [] };
      if (attendeeId === authUid) return { events: [] };
      const hostName = sanitizeDisplayName(ev.data.hostName, await getDisplayName(db, authUid, "Host"));
      const eventTitle = truncate(ev.data.title || "your event", 60);
      const approved = status === "APPROVED";
      return {
        events: [
          {
            recipientId: attendeeId,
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
            dedupeKey: deterministicDedupeKey(["EVENT_RSVP_STATUS", eventId, attendeeId, status]),
          },
        ],
      };
    }

    case "EVENT_UPDATED":
    case "EVENT_CANCELLED":
    case "EVENT_COMPLETED": {
      const eventId = requireSafeId(sourceIds, "eventId");
      const ev = await loadDoc(db, "events", eventId);
      if (!ev) throw new DispatchError("Event not found", 404, "NOT_FOUND");
      if (ev.data.hostId !== authUid) {
        throw new DispatchError("Only the event host can notify attendees", 403, "FORBIDDEN");
      }
      const evStatus = String(ev.data.status || "").toUpperCase();
      if (eventType === "EVENT_CANCELLED" && evStatus !== "CANCELLED") {
        throw new DispatchError("Event is not cancelled", 409, "INVALID_STATE");
      }
      if (eventType === "EVENT_COMPLETED" && evStatus !== "COMPLETED") {
        throw new DispatchError("Event is not completed", 409, "INVALID_STATE");
      }
      const attSnap = await db
        .collection("events")
        .doc(eventId)
        .collection("attendees")
        .where("status", "==", "APPROVED")
        .limit(maxEventFanout)
        .get();
      const recipients = attSnap.docs.map((d) => d.id).filter((uid) => isSafeId(uid) && uid !== authUid);
      const eventTitle = truncate(ev.data.title || "Event", 60);
      const hostName = sanitizeDisplayName(ev.data.hostName, await getDisplayName(db, authUid, "Host"));
      const rev = typeof sourceIds.actionId === "string" && isSafeId(sourceIds.actionId)
        ? sourceIds.actionId
        : evStatus;
      const meta =
        eventType === "EVENT_CANCELLED"
          ? { title: "Event cancelled", body: `${eventTitle} was cancelled by the host.`, sec: "CANCELLED" }
          : eventType === "EVENT_COMPLETED"
          ? { title: "Event completed", body: `${eventTitle} has ended. Share your memories!`, sec: "COMPLETED" }
          : { title: "Event updated", body: `${eventTitle} details were updated. Check the latest time and spot.`, sec: rev };
      return {
        events: recipients.map((recipientId) => ({
          recipientId,
          actorId: authUid,
          actorName: hostName,
          type: "EVENT",
          category: eventType,
          title: meta.title,
          body: meta.body,
          targetType: "EVENT",
          targetId: eventId,
          secondaryId: meta.sec,
          dedupeKey: deterministicDedupeKey([eventType, eventId, recipientId, meta.sec]),
        })),
      };
    }

    case "EVENT_INVITATION": {
      const invitationId = requireSafeId(sourceIds, "invitationId");
      const inv = await loadDoc(db, "eventInvitations", invitationId);
      if (!inv) throw new DispatchError("Invitation not found", 404, "NOT_FOUND");
      if (inv.data.hostId !== authUid) {
        throw new DispatchError("Only the invitation host can send invites", 403, "FORBIDDEN");
      }
      const inviteeId = inv.data.inviteeId;
      if (!inviteeId || !isSafeId(inviteeId) || inviteeId === authUid) return { events: [] };
      const hostName = sanitizeDisplayName(inv.data.hostName, await getDisplayName(db, authUid, "Host"));
      const eventTitle = truncate(inv.data.eventTitle || "an event", 60);
      return {
        events: [
          {
            recipientId: inviteeId,
            actorId: authUid,
            actorName: hostName,
            type: "EVENT",
            category: "EVENT_INVITATION",
            title: "Event invitation",
            body: `${hostName} invited you to ${eventTitle}.`,
            targetType: "EVENT",
            targetId: String(inv.data.eventId || invitationId),
            secondaryId: invitationId,
            dedupeKey: deterministicDedupeKey(["EVENT_INVITATION", invitationId, inviteeId]),
          },
        ],
      };
    }

    case "EVENT_INVITATION_RESPONSE": {
      const invitationId = requireSafeId(sourceIds, "invitationId");
      const inv = await loadDoc(db, "eventInvitations", invitationId);
      if (!inv) throw new DispatchError("Invitation not found", 404, "NOT_FOUND");
      if (inv.data.inviteeId !== authUid) {
        throw new DispatchError("Only the invitee can respond to this invitation", 403, "FORBIDDEN");
      }
      const hostId = inv.data.hostId;
      if (!hostId || !isSafeId(hostId) || hostId === authUid) return { events: [] };
      const status = String(inv.data.status || "").toUpperCase();
      if (status !== "ACCEPTED" && status !== "DECLINED") return { events: [] };
      const inviteeName = sanitizeDisplayName(inv.data.inviteeName, await getDisplayName(db, authUid));
      const eventTitle = truncate(inv.data.eventTitle || "your event", 60);
      const accepted = status === "ACCEPTED";
      return {
        events: [
          {
            recipientId: hostId,
            actorId: authUid,
            actorName: inviteeName,
            type: "EVENT",
            category: accepted ? "EVENT_INVITATION_ACCEPTED" : "EVENT_INVITATION_DECLINED",
            title: accepted ? "Invitation accepted" : "Invitation declined",
            body: accepted
              ? `${inviteeName} accepted your invite to ${eventTitle}.`
              : `${inviteeName} declined your invite to ${eventTitle}.`,
            targetType: "EVENT",
            targetId: String(inv.data.eventId || invitationId),
            secondaryId: `${invitationId}_${status}`,
            dedupeKey: deterministicDedupeKey(["EVENT_INVITATION_RESPONSE", invitationId, status, hostId]),
          },
        ],
      };
    }

    case "EVENT_COMMENT": {
      const eventId = requireSafeId(sourceIds, "eventId");
      const commentId = requireSafeId(sourceIds, "commentId");
      const ev = await loadDoc(db, "events", eventId);
      const comment = await loadSubDoc(db, "events", eventId, "comments", commentId);
      if (!ev || !comment) throw new DispatchError("Event or comment not found", 404, "NOT_FOUND");
      if (comment.data.authorId !== authUid) {
        throw new DispatchError("Caller is not the comment author", 403, "FORBIDDEN");
      }
      const hostId = ev.data.hostId;
      if (!hostId || !isSafeId(hostId) || hostId === authUid) return { events: [] };
      const authorName = sanitizeDisplayName(comment.data.authorName, await getDisplayName(db, authUid));
      const eventTitle = truncate(ev.data.title || "your event", 60);
      return {
        events: [
          {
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
            dedupeKey: deterministicDedupeKey(["EVENT_COMMENT", eventId, commentId, hostId]),
          },
        ],
      };
    }

    case "MEETUP_REQUEST": {
      const meetingId = requireSafeId(sourceIds, "meetingId");
      const m = await loadDoc(db, "meetings", meetingId);
      if (!m) throw new DispatchError("Meeting not found", 404, "NOT_FOUND");
      if (m.data.requesterId !== authUid) {
        throw new DispatchError("Only the requester can notify a new meetup request", 403, "FORBIDDEN");
      }
      if (String(m.data.status || "").toUpperCase() !== "PENDING") return { events: [] };
      const hostId = m.data.hostId;
      if (!hostId || !isSafeId(hostId) || hostId === authUid) return { events: [] };
      const requesterName = sanitizeDisplayName(m.data.requesterName, await getDisplayName(db, authUid));
      const title = truncate(m.data.title || "Meetup", 60);
      return {
        events: [
          {
            recipientId: hostId,
            actorId: authUid,
            actorName: requesterName,
            type: "MEETUP",
            category: "MEETUP_REQUEST",
            title: "New meetup request",
            body: `${requesterName} wants to meet for ${title}.`,
            targetType: "MEETING",
            targetId: meetingId,
            secondaryId: "PENDING",
            dedupeKey: deterministicDedupeKey(["MEETUP_REQUEST", meetingId, hostId]),
          },
        ],
      };
    }

    case "MEETUP_STATUS": {
      const meetingId = requireSafeId(sourceIds, "meetingId");
      const m = await loadDoc(db, "meetings", meetingId);
      if (!m) throw new DispatchError("Meeting not found", 404, "NOT_FOUND");
      const participants = Array.isArray(m.data.participantUids) ? m.data.participantUids : [];
      if (!participants.includes(authUid)) {
        throw new DispatchError("Caller is not a meeting participant", 403, "FORBIDDEN");
      }
      const status = String(m.data.status || "").toUpperCase();
      const title = truncate(m.data.title || "Meetup", 60);
      if (status === "ACCEPTED" || status === "DECLINED") {
        if (m.data.hostId !== authUid) {
          throw new DispatchError("Only the host can accept or decline", 403, "FORBIDDEN");
        }
        const hostName = sanitizeDisplayName(m.data.hostName, await getDisplayName(db, authUid));
        const accepted = status === "ACCEPTED";
        return {
          events: [
            {
              recipientId: m.data.requesterId,
              actorId: authUid,
              actorName: hostName,
              type: "MEETUP",
              category: accepted ? "MEETUP_ACCEPTED" : "MEETUP_DECLINED",
              title: accepted ? "Meetup accepted" : "Meetup declined",
              body: accepted ? `${hostName} accepted ${title}.` : `${hostName} declined ${title}.`,
              targetType: "MEETING",
              targetId: meetingId,
              secondaryId: status,
              dedupeKey: deterministicDedupeKey(["MEETUP_STATUS", meetingId, status, m.data.requesterId]),
            },
          ],
        };
      }
      if (status === "CANCELLED") {
        const recipients = participants.filter((uid) => isSafeId(uid) && uid !== authUid);
        return {
          events: recipients.map((recipientId) => ({
            recipientId,
            actorId: authUid,
            actorName: "AirMate",
            type: "MEETUP",
            category: "MEETUP_CANCELLED",
            title: "Meetup cancelled",
            body: `${title} was cancelled.`,
            targetType: "MEETING",
            targetId: meetingId,
            secondaryId: "CANCELLED",
            dedupeKey: deterministicDedupeKey(["MEETUP_CANCELLED", meetingId, recipientId]),
          })),
        };
      }
      return { events: [] };
    }

    case "FRIENDSHIP_VERIFIED": {
      const friendshipId = requireSafeId(sourceIds, "friendshipId");
      const fr = await loadDoc(db, "friendships", friendshipId);
      if (!fr) throw new DispatchError("Friendship not found", 404, "NOT_FOUND");
      const participants = Array.isArray(fr.data.participantUids) ? fr.data.participantUids : [];
      if (!participants.includes(authUid)) {
        throw new DispatchError("Caller is not a friendship participant", 403, "FORBIDDEN");
      }
      if (String(fr.data.status || "").toUpperCase() !== "VERIFIED") return { events: [] };
      const otherUid = participants.find((uid) => isSafeId(uid) && uid !== authUid);
      if (!otherUid) return { events: [] };
      const callerName = await getDisplayName(db, authUid);
      return {
        events: [
          {
            recipientId: otherUid,
            actorId: authUid,
            actorName: callerName,
            type: "FRIEND",
            category: "FRIENDSHIP_VERIFIED",
            title: "New verified friend",
            body: `You and ${callerName} are now verified friends on AirMate.`,
            targetType: "FRIENDSHIP",
            targetId: friendshipId,
            secondaryId: String(fr.data.sourceMeetingId || ""),
            dedupeKey: deterministicDedupeKey(["FRIENDSHIP_VERIFIED", friendshipId, otherUid]),
          },
        ],
      };
    }

    case "POST_LIKE": {
      const postId = requireSafeId(sourceIds, "postId");
      const post = await loadDoc(db, "posts", postId);
      const like = await loadSubDoc(db, "posts", postId, "likes", authUid);
      if (!post || !like) throw new DispatchError("Post or like not found", 404, "NOT_FOUND");
      const authorId = post.data.authorId;
      if (!authorId || !isSafeId(authorId) || authorId === authUid) return { events: [] };
      const likerName = await getDisplayName(db, authUid);
      return {
        events: [
          {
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
            dedupeKey: deterministicDedupeKey(["POST_LIKE", postId, authUid, authorId]),
          },
        ],
      };
    }

    case "SAFETY_REPORT_ACK": {
      const reportId = requireSafeId(sourceIds, "reportId");
      const report = await loadDoc(db, "reports", reportId);
      if (!report) throw new DispatchError("Report not found", 404, "NOT_FOUND");
      if (report.data.reporterId !== authUid) {
        throw new DispatchError("Only the reporter can receive this acknowledgment", 403, "FORBIDDEN");
      }
      return {
        skipBlockCheck: true,
        events: [
          {
            recipientId: authUid,
            actorId: null,
            actorName: "AirMate Safety",
            type: "SAFETY",
            category: "SAFETY_UPDATE",
            title: "Safety report received",
            body: "Thanks for helping keep AirMate safe. We received your report for review.",
            targetType: "SETTINGS",
            targetId: reportId,
            secondaryId: String(report.data.targetType || ""),
            dedupeKey: deterministicDedupeKey(["SAFETY_REPORT_ACK", reportId, authUid]),
          },
        ],
      };
    }

    default:
      throw new DispatchError("Unsupported eventType", 400, "UNSUPPORTED_EVENT_TYPE");
  }
}

async function handleDispatchRequest({
  body,
  authUid,
  db,
  messaging,
  nowProvider = () => new Date(),
  nowMsProvider = () => Date.now(),
  maxEventFanout = MAX_EVENT_FANOUT_PER_REQUEST,
}) {
  const eventType = assertCleanPayload(body);
  const resolved = await resolveDispatchEvents({
    eventType,
    sourceIds: body.sourceIds,
    authUid,
    db,
    maxEventFanout,
  });

  const results = [];
  for (const event of resolved.events) {
    const out = await deliverNotification({
      db,
      messaging,
      event,
      nowProvider,
      nowMsProvider,
      skipBlockCheck: Boolean(resolved.skipBlockCheck),
    });
    results.push({ status: out.status, dedupeKey: out.dedupeKey });
  }

  return {
    ok: true,
    eventType,
    dispatched: results.length,
    results,
  };
}

async function handleSelfTestPush({
  body,
  authUid,
  db,
  messaging,
  nowProvider = () => new Date(),
  nowMsProvider = () => Date.now(),
}) {
  if (body && typeof body === "object" && !Array.isArray(body)) {
    for (const key of Object.keys(body)) {
      if (FORBIDDEN_CLIENT_KEYS.has(key)) {
        throw new DispatchError(`Forbidden field '${key}' in test request`, 400, "FORBIDDEN_FIELD");
      }
    }
  }

  const nowMs = nowMsProvider();
  const minuteBucket = Math.floor(nowMs / 60000);
  const dedupeKey = deterministicDedupeKey(["PUSH_TEST", authUid, String(minuteBucket)]);
  const result = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: authUid,
      actorId: null,
      actorName: "AirMate",
      type: "SYSTEM",
      category: "PUSH_TEST",
      title: "AirMate test notification",
      body: "Push notifications are connected and working on this device.",
      targetType: "SETTINGS",
      targetId: "PUSH_TEST",
      secondaryId: String(minuteBucket),
      dedupeKey,
    },
    nowProvider,
    nowMsProvider,
    skipBlockCheck: true,
    allowSelf: true,
    skipNotificationWrite: true,
  });

  return {
    ok: true,
    status: result.status,
    dedupeKey: result.dedupeKey,
    alreadySentRecently: result.status === "DUPLICATE_SKIPPED",
    successCount: result.successCount || 0,
    failureCount: result.failureCount || 0,
    prunedTokenCount: result.prunedTokenCount || 0,
  };
}

module.exports = {
  FORBIDDEN_CLIENT_KEYS,
  ALLOWED_EVENT_TYPES,
  DispatchError,
  assertCleanPayload,
  resolveDispatchEvents,
  handleDispatchRequest,
  handleSelfTestPush,
};
