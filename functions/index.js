"use strict";

const { initializeApp } = require("firebase-admin/app");
const { getFirestore, FieldValue } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");
const {
  onDocumentCreated,
  onDocumentUpdated,
  onDocumentWritten,
} = require("firebase-functions/v2/firestore");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const logger = require("firebase-functions/logger");

const {
  deliverNotification,
  deterministicDedupeKey,
  sanitizeDisplayName,
  truncate,
} = require("./notificationCore");

initializeApp();

const db = getFirestore();
const messaging = getMessaging();

async function getDisplayName(uid, fallback = "Someone") {
  if (!uid) return fallback;
  try {
    const pub = await db.collection("publicProfiles").doc(uid).get();
    if (pub.exists && pub.data() && pub.data().displayName) {
      return sanitizeDisplayName(pub.data().displayName, fallback);
    }
    const priv = await db.collection("users").doc(uid).get();
    if (priv.exists && priv.data() && priv.data().displayName) {
      return sanitizeDisplayName(priv.data().displayName, fallback);
    }
  } catch (err) {
    logger.warn("displayName lookup failed", { uid });
  }
  return fallback;
}

async function safeDeliver(event) {
  try {
    const result = await deliverNotification({
      db,
      messaging,
      event,
      nowProvider: () => FieldValue.serverTimestamp(),
    });
    logger.info("notification_delivery", {
      type: event.type,
      category: event.category,
      status: result.status,
      dedupeKey: result.dedupeKey,
      prunedTokenCount: result.prunedTokenCount || 0,
    });
    return result;
  } catch (err) {
    logger.error("notification_delivery_error", {
      type: event.type,
      category: event.category,
      code: err && err.code ? String(err.code) : "UNKNOWN",
    });
    throw err;
  }
}

/**
 * 1. Chat: new message in conversations/{conversationId}/messages/{messageId}.
 * Excludes sender, enforces blocks & preferences, uses privacy-safe preview.
 */
exports.onConversationMessageCreated = onDocumentCreated(
  "conversations/{conversationId}/messages/{messageId}",
  async (event) => {
    const data = event.data && event.data.data();
    if (!data) return;

    const { conversationId, messageId } = event.params;
    const senderId = data.senderId;
    const participants = Array.isArray(data.participantUids) ? data.participantUids : [];
    const recipients = participants.filter((uid) => typeof uid === "string" && uid !== senderId);
    if (recipients.length === 0) return;

    const senderName = await getDisplayName(senderId, "AirMate member");

    await Promise.all(
      recipients.map((recipientId) =>
        safeDeliver({
          recipientId,
          actorId: senderId,
          actorName: senderName,
          type: "MESSAGE",
          category: "CHAT_MESSAGE",
          title: senderName,
          body: "Sent you a message",
          targetType: "CONVERSATION",
          targetId: conversationId,
          secondaryId: messageId,
          dedupeKey: deterministicDedupeKey(["MESSAGE", conversationId, messageId, recipientId]),
        })
      )
    );
  }
);

/**
 * 2. Events: attendee join, leave, RSVP approve, or RSVP decline.
 */
exports.onEventAttendeeWritten = onDocumentWritten(
  "events/{eventId}/attendees/{userId}",
  async (event) => {
    const { eventId, userId } = event.params;
    const before = event.data && event.data.before.exists ? event.data.before.data() : null;
    const after = event.data && event.data.after.exists ? event.data.after.data() : null;

    const eventSnap = await db.collection("events").doc(eventId).get();
    if (!eventSnap.exists) return;
    const evData = eventSnap.data() || {};
    const hostId = evData.hostId;
    const eventTitle = truncate(evData.title || "your event", 60);

    // Attendee joined / requested
    if (!before && after && hostId && hostId !== userId) {
      const attendeeName = sanitizeDisplayName(after.displayName, await getDisplayName(userId));
      const isRequest = after.status === "REQUESTED";
      await safeDeliver({
        recipientId: hostId,
        actorId: userId,
        actorName: attendeeName,
        type: "EVENT",
        category: isRequest ? "EVENT_RSVP_REQUEST" : "EVENT_JOIN",
        title: isRequest ? "New RSVP request" : "New attendee joined",
        body: isRequest
          ? `${attendeeName} requested to join ${eventTitle}.`
          : `${attendeeName} joined ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: userId,
        dedupeKey: deterministicDedupeKey([
          "EVENT_ATTENDEE_CREATE",
          eventId,
          userId,
          after.status,
        ]),
      });
      return;
    }

    // Attendee left
    if (before && !after && hostId && hostId !== userId) {
      const attendeeName = sanitizeDisplayName(before.displayName, await getDisplayName(userId));
      await safeDeliver({
        recipientId: hostId,
        actorId: userId,
        actorName: attendeeName,
        type: "EVENT",
        category: "EVENT_LEAVE",
        title: "Attendee left event",
        body: `${attendeeName} left ${eventTitle}.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: userId,
        dedupeKey: deterministicDedupeKey([
          "EVENT_ATTENDEE_LEAVE",
          eventId,
          userId,
          event.id || "",
        ]),
      });
      return;
    }

    // Host approved or declined RSVP
    if (before && after && before.status !== after.status && hostId && userId !== hostId) {
      if (after.status === "APPROVED" || after.status === "DECLINED") {
        const hostName = sanitizeDisplayName(evData.hostName, await getDisplayName(hostId, "Host"));
        const approved = after.status === "APPROVED";
        await safeDeliver({
          recipientId: userId,
          actorId: hostId,
          actorName: hostName,
          type: "EVENT",
          category: approved ? "EVENT_RSVP_APPROVED" : "EVENT_RSVP_DECLINED",
          title: approved ? "RSVP approved" : "RSVP declined",
          body: approved
            ? `You're in for ${eventTitle}.`
            : `Your request to join ${eventTitle} was declined.`,
          targetType: "EVENT",
          targetId: eventId,
          secondaryId: after.status,
          dedupeKey: deterministicDedupeKey([
            "EVENT_RSVP_STATUS",
            eventId,
            userId,
            after.status,
            after.updatedAt && after.updatedAt.toMillis ? after.updatedAt.toMillis() : event.id,
          ]),
        });
      }
    }
  }
);

/**
 * 3. Events: cancellation or schedule/venue update affecting approved attendees.
 */
exports.onEventUpdated = onDocumentUpdated("events/{eventId}", async (event) => {
  const { eventId } = event.params;
  const before = event.data && event.data.before.data();
  const after = event.data && event.data.after.data();
  if (!before || !after) return;

  const cancelled = before.status !== "CANCELLED" && after.status === "CANCELLED";
  const detailsChanged =
    before.title !== after.title ||
    before.scheduledLabel !== after.scheduledLabel ||
    before.venueLabel !== after.venueLabel ||
    before.areaLabel !== after.areaLabel;

  if (!cancelled && !detailsChanged) return;

  const attendeesSnap = await db
    .collection("events")
    .doc(eventId)
    .collection("attendees")
    .where("status", "==", "APPROVED")
    .limit(200)
    .get();

  const recipients = attendeesSnap.docs
    .map((d) => d.id)
    .filter((uid) => uid !== after.hostId);
  if (recipients.length === 0) return;

  const eventTitle = truncate(after.title || "Event", 60);
  const hostName = sanitizeDisplayName(after.hostName, "Host");

  await Promise.all(
    recipients.map((recipientId) =>
      safeDeliver({
        recipientId,
        actorId: after.hostId,
        actorName: hostName,
        type: "EVENT",
        category: cancelled ? "EVENT_CANCELLED" : "EVENT_UPDATED",
        title: cancelled ? "Event cancelled" : "Event updated",
        body: cancelled
          ? `${eventTitle} was cancelled by the host.`
          : `${eventTitle} details were updated. Check the latest time and spot.`,
        targetType: "EVENT",
        targetId: eventId,
        secondaryId: cancelled ? "CANCELLED" : "UPDATED",
        dedupeKey: deterministicDedupeKey([
          cancelled ? "EVENT_CANCELLED" : "EVENT_UPDATED",
          eventId,
          recipientId,
          after.updatedAt && after.updatedAt.toMillis ? after.updatedAt.toMillis() : event.id,
        ]),
      })
    )
  );
});

/**
 * 4. Events: new comment on events/{eventId}/comments/{commentId}.
 */
exports.onEventCommentCreated = onDocumentCreated(
  "events/{eventId}/comments/{commentId}",
  async (event) => {
    const { eventId, commentId } = event.params;
    const data = event.data && event.data.data();
    if (!data) return;

    const eventSnap = await db.collection("events").doc(eventId).get();
    if (!eventSnap.exists) return;
    const evData = eventSnap.data() || {};
    const hostId = evData.hostId;
    if (!hostId || hostId === data.authorId) return;

    const authorName = sanitizeDisplayName(data.authorName, await getDisplayName(data.authorId));
    const eventTitle = truncate(evData.title || "your event", 60);

    await safeDeliver({
      recipientId: hostId,
      actorId: data.authorId,
      actorName: authorName,
      type: "EVENT",
      category: "EVENT_COMMENT",
      title: "New event note",
      body: `${authorName} posted on ${eventTitle}.`,
      targetType: "EVENT",
      targetId: eventId,
      secondaryId: commentId,
      dedupeKey: deterministicDedupeKey(["EVENT_COMMENT", eventId, commentId, hostId]),
    });
  }
);

/**
 * 5. Find Company / Meetups: new request, accepted/declined, or cancelled.
 */
exports.onMeetingWritten = onDocumentWritten("meetings/{meetingId}", async (event) => {
  const { meetingId } = event.params;
  const before = event.data && event.data.before.exists ? event.data.before.data() : null;
  const after = event.data && event.data.after.exists ? event.data.after.data() : null;
  if (!after) return;

  const title = truncate(after.title || "Meetup", 60);

  // New meetup request -> notify host
  if (!before && after.status === "PENDING") {
    const requesterName = sanitizeDisplayName(
      after.requesterName,
      await getDisplayName(after.requesterId)
    );
    await safeDeliver({
      recipientId: after.hostId,
      actorId: after.requesterId,
      actorName: requesterName,
      type: "MEETUP",
      category: "MEETUP_REQUEST",
      title: "New meetup request",
      body: `${requesterName} wants to meet for ${title}.`,
      targetType: "MEETING",
      targetId: meetingId,
      secondaryId: "PENDING",
      dedupeKey: deterministicDedupeKey(["MEETUP_REQUEST", meetingId, after.hostId]),
    });
    return;
  }

  if (!before || before.status === after.status) return;

  // Host accepted or declined -> notify requester
  if (after.status === "ACCEPTED" || after.status === "DECLINED") {
    const hostName = sanitizeDisplayName(after.hostName, await getDisplayName(after.hostId));
    const accepted = after.status === "ACCEPTED";
    await safeDeliver({
      recipientId: after.requesterId,
      actorId: after.hostId,
      actorName: hostName,
      type: "MEETUP",
      category: accepted ? "MEETUP_ACCEPTED" : "MEETUP_DECLINED",
      title: accepted ? "Meetup accepted" : "Meetup declined",
      body: accepted
        ? `${hostName} accepted ${title}.`
        : `${hostName} declined ${title}.`,
      targetType: "MEETING",
      targetId: meetingId,
      secondaryId: after.status,
      dedupeKey: deterministicDedupeKey(["MEETUP_STATUS", meetingId, after.status, after.requesterId]),
    });
    return;
  }

  // Cancelled -> notify both participants (excluding any unknown actor)
  if (after.status === "CANCELLED") {
    const participants = Array.isArray(after.participantUids) ? after.participantUids : [];
    await Promise.all(
      participants.map((recipientId) =>
        safeDeliver({
          recipientId,
          actorId: null,
          actorName: "AirMate",
          type: "MEETUP",
          category: "MEETUP_CANCELLED",
          title: "Meetup cancelled",
          body: `${title} was cancelled.`,
          targetType: "MEETING",
          targetId: meetingId,
          secondaryId: "CANCELLED",
          dedupeKey: deterministicDedupeKey(["MEETUP_CANCELLED", meetingId, recipientId]),
        })
      )
    );
  }
});

/**
 * 6. Verified Friendship: created after mutual meetup completion.
 */
exports.onFriendshipCreated = onDocumentCreated("friendships/{friendshipId}", async (event) => {
  const { friendshipId } = event.params;
  const data = event.data && event.data.data();
  if (!data || data.status !== "VERIFIED") return;

  const participants = Array.isArray(data.participantUids) ? data.participantUids : [];
  if (participants.length !== 2) return;

  const [uidA, uidB] = participants;
  const nameA =
    uidA === data.requesterId
      ? sanitizeDisplayName(data.requesterName, await getDisplayName(uidA))
      : sanitizeDisplayName(data.recipientName, await getDisplayName(uidA));
  const nameB =
    uidB === data.requesterId
      ? sanitizeDisplayName(data.requesterName, await getDisplayName(uidB))
      : sanitizeDisplayName(data.recipientName, await getDisplayName(uidB));

  await Promise.all([
    safeDeliver({
      recipientId: uidA,
      actorId: uidB,
      actorName: nameB,
      type: "FRIEND",
      category: "FRIENDSHIP_VERIFIED",
      title: "New verified friend",
      body: `You and ${nameB} are now verified friends on AirMate.`,
      targetType: "FRIENDSHIP",
      targetId: friendshipId,
      secondaryId: data.sourceMeetingId || "",
      dedupeKey: deterministicDedupeKey(["FRIENDSHIP_VERIFIED", friendshipId, uidA]),
    }),
    safeDeliver({
      recipientId: uidB,
      actorId: uidA,
      actorName: nameA,
      type: "FRIEND",
      category: "FRIENDSHIP_VERIFIED",
      title: "New verified friend",
      body: `You and ${nameA} are now verified friends on AirMate.`,
      targetType: "FRIENDSHIP",
      targetId: friendshipId,
      secondaryId: data.sourceMeetingId || "",
      dedupeKey: deterministicDedupeKey(["FRIENDSHIP_VERIFIED", friendshipId, uidB]),
    }),
  ]);
});

/**
 * 7. Feed: post like (self-likes excluded).
 * Note: AirMate currently supports post likes (posts/{postId}/likes/{userId}) and
 * event comments (events/{eventId}/comments/{commentId}). Feed post comments do not
 * yet exist in the client schema or Firestore rules.
 */
exports.onPostLikeCreated = onDocumentCreated("posts/{postId}/likes/{userId}", async (event) => {
  const { postId, userId } = event.params;
  const postSnap = await db.collection("posts").doc(postId).get();
  if (!postSnap.exists) return;
  const postData = postSnap.data() || {};
  const authorId = postData.authorId;
  if (!authorId || authorId === userId) return;

  const likerName = await getDisplayName(userId);
  await safeDeliver({
    recipientId: authorId,
    actorId: userId,
    actorName: likerName,
    type: "FEED",
    category: "POST_LIKE",
    title: "New like on your post",
    body: `${likerName} liked your post.`,
    targetType: "POST",
    targetId: postId,
    secondaryId: userId,
    dedupeKey: deterministicDedupeKey(["POST_LIKE", postId, userId, authorId]),
  });
});

/**
 * 8. Account & Safety: confirmation notification when user files a safety report.
 * Non-marketing, cannot be silenced by non-critical preference toggles.
 */
exports.onReportCreated = onDocumentCreated("reports/{reportId}", async (event) => {
  const { reportId } = event.params;
  const data = event.data && event.data.data();
  if (!data || !data.reporterId) return;

  await safeDeliver({
    recipientId: data.reporterId,
    actorId: null,
    actorName: "AirMate Safety",
    type: "SAFETY",
    category: "SAFETY_UPDATE",
    title: "Safety report received",
    body: "Thanks for helping keep AirMate safe. We received your report for review.",
    targetType: "SETTINGS",
    targetId: reportId,
    secondaryId: data.targetType || "",
    dedupeKey: deterministicDedupeKey(["SAFETY_REPORT_ACK", reportId, data.reporterId]),
  });
});

/**
 * 9. Scheduled approaching-meetup reminder (every 15 minutes).
 * Notifies participants when an ACCEPTED meetup expires within 60 minutes.
 */
exports.onMeetupReminderTick = onSchedule("every 15 minutes", async () => {
  const nowMs = Date.now();
  const soonMs = nowMs + 60 * 60 * 1000;

  const snap = await db
    .collection("meetings")
    .where("status", "==", "ACCEPTED")
    .where("expiresAt", ">=", new Date(nowMs))
    .where("expiresAt", "<=", new Date(soonMs))
    .limit(50)
    .get();

  if (snap.empty) return;

  const tasks = [];
  for (const doc of snap.docs) {
    const data = doc.data() || {};
    const participants = Array.isArray(data.participantUids) ? data.participantUids : [];
    const title = truncate(data.title || "Upcoming meetup", 60);
    for (const recipientId of participants) {
      tasks.push(
        safeDeliver({
          recipientId,
          actorId: null,
          actorName: "AirMate",
          type: "MEETUP",
          category: "MEETUP_REMINDER",
          title: "Meetup coming up soon",
          body: `${title} is starting soon.`,
          targetType: "MEETING",
          targetId: doc.id,
          secondaryId: "REMINDER_60M",
          dedupeKey: deterministicDedupeKey(["MEETUP_REMINDER_60M", doc.id, recipientId]),
        })
      );
    }
  }
  await Promise.all(tasks);
});
