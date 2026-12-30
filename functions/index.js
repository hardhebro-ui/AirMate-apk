"use strict";

const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, FieldValue } = require("firebase-admin/firestore");
const { getFunctions } = require("firebase-admin/functions");
const { getMessaging } = require("firebase-admin/messaging");
const {
  onDocumentCreated,
  onDocumentUpdated,
  onDocumentWritten,
} = require("firebase-functions/v2/firestore");
const { onRequest } = require("firebase-functions/v2/https");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { onTaskDispatched } = require("firebase-functions/v2/tasks");
const { defineBoolean, defineInt } = require("firebase-functions/params");
const logger = require("firebase-functions/logger");

const {
  deliverNotification,
  deterministicDedupeKey,
  sanitizeDisplayName,
  truncate,
} = require("./notificationCore");
const { DEFAULT_REGION, DELETION_TASK_QUEUE_NAME } = require("./config");
const { createApiHandler } = require("./httpApi");
const {
  processDeletionTask,
  reconcileAccountDeletions,
} = require("./accountDeletion");
const { runCancelledEventCleanup } = require("./cancelledEventCleanup");

initializeApp();

const db = getFirestore();
const auth = getAuth();
const messaging = getMessaging();

// Runtime parameters (ALL destructive/cleanup features strictly default to disabled / dry-run).
// Email sending is intentionally disabled in this migration phase.
const PARAM_DELETION_GRACE_ENABLED = defineBoolean("ACCOUNT_DELETION_GRACE_ENABLED", { default: false });
const PARAM_DELETION_PROCESSING_ENABLED = defineBoolean("ACCOUNT_DELETION_PROCESSING_ENABLED", { default: false });
const PARAM_DELETION_DRY_RUN = defineBoolean("ACCOUNT_DELETION_DRY_RUN", { default: true });
const PARAM_DELETION_GRACE_DAYS = defineInt("ACCOUNT_DELETION_GRACE_DAYS", { default: 7 });
const PARAM_CANCELLED_EVENT_CLEANUP_ENABLED = defineBoolean("CANCELLED_EVENT_CLEANUP_ENABLED", { default: false });
const PARAM_CLEANUP_DRY_RUN = defineBoolean("CLEANUP_DRY_RUN", { default: true });
const PARAM_CANCELLED_EVENT_RETENTION_DAYS = defineInt("CANCELLED_EVENT_RETENTION_DAYS", { default: 30 });

function readRuntimeEnv() {
  return {
    GCLOUD_PROJECT: process.env.GCLOUD_PROJECT || process.env.GCP_PROJECT || "project-life-1066c",
    AIRMATE_FUNCTIONS_REGION: DEFAULT_REGION,
    ACCOUNT_DELETION_GRACE_ENABLED: PARAM_DELETION_GRACE_ENABLED.value(),
    ACCOUNT_DELETION_PROCESSING_ENABLED: PARAM_DELETION_PROCESSING_ENABLED.value(),
    ACCOUNT_DELETION_DRY_RUN: PARAM_DELETION_DRY_RUN.value(),
    ACCOUNT_DELETION_GRACE_DAYS: PARAM_DELETION_GRACE_DAYS.value(),
    CANCELLED_EVENT_CLEANUP_ENABLED: PARAM_CANCELLED_EVENT_CLEANUP_ENABLED.value(),
    CLEANUP_DRY_RUN: PARAM_CLEANUP_DRY_RUN.value(),
    CANCELLED_EVENT_RETENTION_DAYS: PARAM_CANCELLED_EVENT_RETENTION_DAYS.value(),
  };
}

const MAX_CLOUD_TASK_DELAY_SEC = 29 * 24 * 60 * 60; // Safely below Cloud Tasks 30-day horizon

const taskScheduler = {
  async scheduleDeletion({ uid, requestVersion, scheduledDeletionAtMs, taskId }) {
    const queue = getFunctions().taskQueue(
      `locations/${DEFAULT_REGION}/functions/${DELETION_TASK_QUEUE_NAME}`
    );
    const rawDelaySec = Math.max(0, Math.ceil((scheduledDeletionAtMs - Date.now()) / 1000));
    const delaySec = Math.min(rawDelaySec, MAX_CLOUD_TASK_DELAY_SEC);
    await queue.enqueue(
      { uid, requestVersion },
      {
        id: taskId,
        scheduleDelaySeconds: delaySec,
        dispatchDeadlineSeconds: 300,
      }
    );
    return { scheduled: true, taskId, cappedDelay: rawDelaySec > MAX_CLOUD_TASK_DELAY_SEC };
  },
};

const apiHandler = createApiHandler({
  db,
  auth,
  messaging,
  getEnv: readRuntimeEnv,
  nowProvider: () => FieldValue.serverTimestamp(),
  nowMsProvider: () => Date.now(),
  taskScheduler,
  log: (entry) => logger.info(entry.event || "airmate_api", entry),
});

/**
 * Primary Google-native HTTP API (Cloud Functions Gen 2 / Cloud Run).
 * Exposes exact compatibility routes for AirMate mobile clients:
 *   GET  /health
 *   POST /v1/notifications/dispatch
 *   POST /v1/notifications/test
 *   POST /v1/account/deletion/request
 *   GET  /v1/account/deletion/status
 *   POST /v1/account/deletion/cancel
 *   POST /v1/account/cleanup  -> 410 GONE (GRACE_PERIOD_REQUIRED)
 */
exports.airmateApi = onRequest(
  {
    region: DEFAULT_REGION,
    invoker: "public",
    cors: false,
    maxInstances: 40,
    concurrency: 80,
    memory: "256MiB",
    timeoutSeconds: 30,
  },
  apiHandler
);

/**
 * OIDC-authenticated Cloud Tasks worker for durable 7-day account deletion execution.
 * Runs bounded stages, persists stageCursor after every step, chains continuations,
 * and deletes Firebase Auth strictly last.
 */
exports.processAccountDeletionTask = onTaskDispatched(
  {
    region: DEFAULT_REGION,
    retryConfig: {
      maxAttempts: 10,
      minBackoffSeconds: 60,
      maxBackoffSeconds: 3600,
      maxDoublings: 5,
    },
    rateLimits: {
      maxConcurrentDispatches: 5,
      maxDispatchesPerSecond: 2,
    },
    maxInstances: 10,
    concurrency: 1,
    memory: "512MiB",
    timeoutSeconds: 300,
  },
  async (req) => {
    const res = await processDeletionTask({
      payload: req.data || {},
      db,
      auth,
      env: readRuntimeEnv(),
      nowMs: Date.now(),
      taskScheduler,
    });
    logger.info("account_deletion_task_result", {
      status: res.status,
      currentStage: res.currentStage || null,
      errorCode: res.errorCode || res.conflictErrorCode || null,
    });
  }
);

/**
 * Cloud Scheduler reconciliation safety net for missed or expired-lease deletion tasks.
 * Never sends emails; strictly disabled / dry-run until explicitly enabled in parameters.
 */
exports.reconcileAccountDeletions = onSchedule(
  {
    schedule: "0 * * * *",
    timeZone: "UTC",
    region: DEFAULT_REGION,
    maxInstances: 1,
    memory: "256MiB",
    timeoutSeconds: 120,
  },
  async () => {
    const report = await reconcileAccountDeletions({
      db,
      auth,
      env: readRuntimeEnv(),
      nowMs: Date.now(),
      taskScheduler,
      maxCandidates: 10,
      executeInline: false,
    });
    logger.info("reconcile_account_deletions", report);
  }
);

/**
 * Cloud Scheduler cancelled-event cleanup (`0 3 * * *` UTC).
 * Strictly disabled and dry-run by default. Never deletes reports/users/conversations/meetings/friendships.
 */
exports.cleanupCancelledEvents = onSchedule(
  {
    schedule: "0 3 * * *",
    timeZone: "UTC",
    region: DEFAULT_REGION,
    maxInstances: 1,
    memory: "256MiB",
    timeoutSeconds: 300,
  },
  async () => {
    const report = await runCancelledEventCleanup({
      db,
      env: readRuntimeEnv(),
      nowMs: Date.now(),
      maxEventsPerRun: 10,
    });
    logger.info("cleanup_cancelled_events", report);
  }
);

// ---------------------------------------------------------------------------
// Existing Build 03G Firestore Triggers & Meetup Reminder Scheduler (preserved)
// All route through updated notificationCore.js with PENDING/PROCESSING suppression.
// ---------------------------------------------------------------------------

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
  } catch {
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
      nowMsProvider: () => Date.now(),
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

exports.onConversationMessageCreated = onDocumentCreated(
  { document: "conversations/{conversationId}/messages/{messageId}", region: DEFAULT_REGION },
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

exports.onEventAttendeeWritten = onDocumentWritten(
  { document: "events/{eventId}/attendees/{userId}", region: DEFAULT_REGION },
  async (event) => {
    const { eventId, userId } = event.params;
    const before = event.data && event.data.before.exists ? event.data.before.data() : null;
    const after = event.data && event.data.after.exists ? event.data.after.data() : null;

    const eventSnap = await db.collection("events").doc(eventId).get();
    if (!eventSnap.exists) return;
    const evData = eventSnap.data() || {};
    const hostId = evData.hostId;
    const eventTitle = truncate(evData.title || "your event", 60);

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
        dedupeKey: deterministicDedupeKey(["EVENT_ATTENDEE_CREATE", eventId, userId, after.status]),
      });
      return;
    }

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
        dedupeKey: deterministicDedupeKey(["EVENT_ATTENDEE_LEAVE", eventId, userId, event.id || ""]),
      });
      return;
    }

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

exports.onEventUpdated = onDocumentUpdated(
  { document: "events/{eventId}", region: DEFAULT_REGION },
  async (event) => {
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
    const recipients = attendeesSnap.docs.map((d) => d.id).filter((uid) => uid !== after.hostId);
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
  }
);

exports.onEventCommentCreated = onDocumentCreated(
  { document: "events/{eventId}/comments/{commentId}", region: DEFAULT_REGION },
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

exports.onMeetingWritten = onDocumentWritten(
  { document: "meetings/{meetingId}", region: DEFAULT_REGION },
  async (event) => {
    const { meetingId } = event.params;
    const before = event.data && event.data.before.exists ? event.data.before.data() : null;
    const after = event.data && event.data.after.exists ? event.data.after.data() : null;
    if (!after) return;

    const title = truncate(after.title || "Meetup", 60);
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
        body: accepted ? `${hostName} accepted ${title}.` : `${hostName} declined ${title}.`,
        targetType: "MEETING",
        targetId: meetingId,
        secondaryId: after.status,
        dedupeKey: deterministicDedupeKey(["MEETUP_STATUS", meetingId, after.status, after.requesterId]),
      });
      return;
    }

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
  }
);

exports.onFriendshipCreated = onDocumentCreated(
  { document: "friendships/{friendshipId}", region: DEFAULT_REGION },
  async (event) => {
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
  }
);

exports.onPostLikeCreated = onDocumentCreated(
  { document: "posts/{postId}/likes/{userId}", region: DEFAULT_REGION },
  async (event) => {
    const { postId, userId } = event.params;
    const postSnap = await db.collection("posts").doc(postId).get();
    if (!postSnap.exists) return;
    const authorId = (postSnap.data() || {}).authorId;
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
  }
);

exports.onReportCreated = onDocumentCreated(
  { document: "reports/{reportId}", region: DEFAULT_REGION },
  async (event) => {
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
  }
);

exports.onMeetupReminderTick = onSchedule(
  { schedule: "every 15 minutes", timeZone: "UTC", region: DEFAULT_REGION, maxInstances: 1 },
  async () => {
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
  }
);
