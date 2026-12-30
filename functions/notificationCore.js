"use strict";

const crypto = require("crypto");

const DEFAULT_PREFS = Object.freeze({
  enabled: true,
  messages: true,
  events: true,
  meetups: true,
  friendships: true,
  feedActivity: true,
  accountAndSafety: true,
});

const INVALID_TOKEN_CODES = new Set([
  "messaging/registration-token-not-registered",
  "messaging/invalid-registration-token",
]);

const TERMINAL_OR_ACTIVE_STATUSES = new Set([
  "SENT",
  "NO_TOKENS",
  "PARTIAL_FAILURE",
  "SKIPPED_PREF",
  "SKIPPED_BLOCKED",
  "SKIPPED_SELF",
  "SKIPPED_PENDING_DELETION",
  "IN_FLIGHT",
]);

const STALE_IN_FLIGHT_MS = 5 * 60 * 1000;

function extractMillisSafe(raw) {
  if (!raw) return null;
  if (raw instanceof Date) return Number.isFinite(raw.getTime()) ? raw.getTime() : null;
  if (typeof raw === "object" && typeof raw.toMillis === "function") {
    const ms = raw.toMillis();
    return Number.isFinite(ms) ? ms : null;
  }
  if (typeof raw === "object" && typeof raw.toDate === "function") {
    const d = raw.toDate();
    return d instanceof Date && Number.isFinite(d.getTime()) ? d.getTime() : null;
  }
  if (typeof raw === "string") {
    const ms = Date.parse(raw.trim());
    return Number.isFinite(ms) ? ms : null;
  }
  return null;
}

function truncate(value, maxLen) {
  if (typeof value !== "string") return "";
  const compact = value.replace(/\s+/g, " ").trim();
  if (compact.length <= maxLen) return compact;
  return compact.slice(0, Math.max(0, maxLen - 1)).trimEnd() + "…";
}

function deterministicDedupeKey(parts) {
  const normalized = (Array.isArray(parts) ? parts : [String(parts ?? "")])
    .map((p) => String(p ?? "").trim())
    .join("|");
  const digest = crypto.createHash("sha256").update(normalized, "utf8").digest("hex");
  return `notif_${digest.slice(0, 32)}`;
}

function channelIdForType(type) {
  switch (String(type || "").toUpperCase()) {
    case "MESSAGE":
      return "airmate_messages";
    case "EVENT":
    case "MEETUP":
      return "airmate_events_meetups";
    case "FRIEND":
    case "FEED":
      return "airmate_social";
    case "SAFETY":
    case "SYSTEM":
    default:
      return "airmate_important";
  }
}

function isAllowedByPreferences(type, category, prefs) {
  const upperType = String(type || "").toUpperCase();
  const upperCategory = String(category || "").toUpperCase();
  if (
    upperType === "SAFETY" ||
    upperCategory === "ACCOUNT_SECURITY" ||
    upperCategory === "SAFETY_UPDATE"
  ) {
    return true;
  }

  const effective = { ...DEFAULT_PREFS, ...(prefs || {}) };
  if (effective.enabled === false) {
    return false;
  }

  switch (upperType) {
    case "MESSAGE":
      return effective.messages !== false;
    case "EVENT":
      return effective.events !== false;
    case "MEETUP":
      return effective.meetups !== false;
    case "FRIEND":
      return effective.friendships !== false;
    case "FEED":
      return effective.feedActivity !== false;
    default:
      return true;
  }
}

function isInvalidTokenError(errorCode) {
  return INVALID_TOKEN_CODES.has(String(errorCode || "").trim());
}

function sanitizeDisplayName(name, fallback = "Someone") {
  const clean = truncate(name || "", 80);
  return clean || fallback;
}

function buildNotificationRecord(event, nowValue) {
  const type = String(event.type || "SYSTEM").toUpperCase();
  const allowedTypes = new Set([
    "EVENT",
    "MEETUP",
    "FRIEND",
    "MESSAGE",
    "FEED",
    "SAFETY",
    "SYSTEM",
  ]);
  const safeType = allowedTypes.has(type) ? type : "SYSTEM";

  // Privacy-safe preview: never leak raw DM text on lock screens or notification docs.
  const rawBody =
    safeType === "MESSAGE" ? "Sent you a message" : String(event.body || "");

  const record = {
    userId: String(event.recipientId),
    type: safeType,
    title: truncate(event.title || "AirMate Update", 100) || "AirMate Update",
    body: truncate(rawBody, 300),
    read: false,
    createdAt: nowValue,
  };

  if (event.category) record.category = truncate(String(event.category), 64);
  if (event.actorId) record.actorId = truncate(String(event.actorId), 128);
  if (event.actorName) record.actorName = sanitizeDisplayName(event.actorName, "");
  if (event.targetType) record.targetType = truncate(String(event.targetType).toUpperCase(), 40);
  if (event.targetId) record.targetId = truncate(String(event.targetId), 160);
  if (event.secondaryId) record.secondaryId = truncate(String(event.secondaryId), 160);
  if (event.dedupeKey) record.dedupeKey = truncate(String(event.dedupeKey), 200);

  return record;
}

async function isBlockedBetween(db, uidA, uidB) {
  if (!uidA || !uidB || uidA === uidB) return false;
  const [aBlocksB, bBlocksA] = await Promise.all([
    db.collection("users").doc(uidA).collection("blockedUsers").doc(uidB).get(),
    db.collection("users").doc(uidB).collection("blockedUsers").doc(uidA).get(),
  ]);
  return Boolean(aBlocksB.exists || bBlocksA.exists);
}

async function isPendingDeletionRecipient(db, recipientId) {
  const snap = await db.collection("accountDeletionRequests").doc(recipientId).get();
  if (!snap || !snap.exists) return false;
  const status = String((snap.data() || {}).status || "").toUpperCase();
  return status === "PENDING" || status === "PROCESSING";
}

async function loadRecipientPreferences(db, recipientId) {
  const snap = await db
    .collection("users")
    .doc(recipientId)
    .collection("notificationPreferences")
    .doc("default")
    .get();
  if (!snap.exists) return { ...DEFAULT_PREFS };
  return { ...DEFAULT_PREFS, ...(snap.data() || {}) };
}

function buildMulticastPayload(tokens, record, dedupeKey) {
  const channelId = channelIdForType(record.type);
  const data = {
    notificationId: dedupeKey,
    type: record.type,
    category: record.category || "",
    targetType: record.targetType || "",
    targetId: record.targetId || "",
    secondaryId: record.secondaryId || "",
    actorName: record.actorName || "",
    title: record.title,
    body: record.body,
  };

  return {
    tokens,
    notification: {
      title: record.title,
      body: record.body,
    },
    data,
    android: {
      priority: "high",
      collapseKey: dedupeKey.slice(0, 64),
      notification: {
        channelId,
        icon: "ic_notification_airmate",
        tag: dedupeKey,
        visibility: "PRIVATE",
        defaultSound: true,
      },
    },
  };
}

/**
 * Core server-side notification delivery pipeline.
 * Validates recipient, self-action exclusion, pending-deletion suppression,
 * mutual block check, preferences, transactional idempotency (with stale IN_FLIGHT recovery),
 * persistent in-app record write, FCM multicast send, and automatic stale token pruning.
 * Never logs raw FCM tokens.
 */
async function deliverNotification({
  db,
  messaging,
  event,
  nowProvider = () => new Date(),
  nowMsProvider = () => Date.now(),
  skipBlockCheck = false,
  allowSelf = false,
  skipNotificationWrite = false,
}) {
  if (!event || !event.recipientId) {
    return { status: "INVALID_EVENT", reason: "missing_recipient" };
  }

  const recipientId = String(event.recipientId).trim();
  const actorId = event.actorId ? String(event.actorId).trim() : null;
  const dedupeKey = event.dedupeKey
    ? String(event.dedupeKey).trim()
    : deterministicDedupeKey([
        event.type,
        event.category,
        recipientId,
        event.targetType,
        event.targetId,
        event.secondaryId,
        actorId,
      ]);

  if (!allowSelf && actorId && actorId === recipientId) {
    return { status: "SKIPPED_SELF", dedupeKey };
  }

  const isSafety =
    String(event.type || "").toUpperCase() === "SAFETY" ||
    String(event.category || "").toUpperCase() === "ACCOUNT_SECURITY" ||
    String(event.category || "").toUpperCase() === "SAFETY_UPDATE";

  // Suppress non-safety notifications while recipient account deletion is PENDING or PROCESSING.
  // Never deletes the recipient's FCM tokens so recovery preserves instant notification delivery.
  if (!isSafety && (await isPendingDeletionRecipient(db, recipientId))) {
    return { status: "SKIPPED_PENDING_DELETION", dedupeKey };
  }

  if (!skipBlockCheck && !isSafety && actorId) {
    const blocked = await isBlockedBetween(db, recipientId, actorId);
    if (blocked) {
      return { status: "SKIPPED_BLOCKED", dedupeKey };
    }
  }

  const prefs = await loadRecipientPreferences(db, recipientId);
  if (!isAllowedByPreferences(event.type, event.category, prefs)) {
    return { status: "SKIPPED_PREF", dedupeKey };
  }

  const now = nowProvider();
  const nowMs = nowMsProvider();
  const logRef = db.collection("notificationDeliveryLogs").doc(dedupeKey);
  const notifRef = db.collection("notifications").doc(dedupeKey);

  // Transactional idempotency claim prevents duplicate writes/sends on retries
  // and safely recovers abandoned IN_FLIGHT entries older than 5 minutes.
  let claimed = false;
  let existingStatus = null;
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(logRef);
    if (snap.exists) {
      const data = snap.data() || {};
      existingStatus = data.status || "SENT";
      if (TERMINAL_OR_ACTIVE_STATUSES.has(existingStatus)) {
        if (existingStatus === "IN_FLIGHT") {
          const updatedMs = extractMillisSafe(data.updatedAt) ?? extractMillisSafe(data.createdAt);
          const isStale = updatedMs !== null && nowMs - updatedMs >= STALE_IN_FLIGHT_MS;
          if (!isStale) {
            return;
          }
        } else {
          return;
        }
      }
      tx.set(
        logRef,
        {
          dedupeKey,
          recipientId,
          type: String(event.type || "SYSTEM").toUpperCase(),
          category: event.category || "",
          status: "IN_FLIGHT",
          attempts: (Number(data.attempts) || 0) + 1,
          updatedAt: now,
        },
        { merge: true }
      );
      claimed = true;
    } else {
      tx.set(logRef, {
        dedupeKey,
        recipientId,
        type: String(event.type || "SYSTEM").toUpperCase(),
        category: event.category || "",
        status: "IN_FLIGHT",
        attempts: 1,
        createdAt: now,
        updatedAt: now,
      });
      claimed = true;
    }
  });

  if (!claimed) {
    return { status: "DUPLICATE_SKIPPED", dedupeKey, previousStatus: existingStatus };
  }

  const record = buildNotificationRecord({ ...event, dedupeKey }, now);
  if (!skipNotificationWrite) {
    await notifRef.set(record, { merge: false });
  }

  const tokenSnap = await db.collection("users").doc(recipientId).collection("fcmTokens").get();
  const seenTokens = new Set();
  const tokenEntries = [];
  for (const doc of tokenSnap.docs) {
    const data = doc.data() || {};
    const token = typeof data.token === "string" ? data.token.trim() : "";
    if (token.length >= 10 && !seenTokens.has(token)) {
      seenTokens.add(token);
      tokenEntries.push({ docId: doc.id, token });
    }
  }

  if (tokenEntries.length === 0) {
    await logRef.set(
      {
        status: "NO_TOKENS",
        successCount: 0,
        failureCount: 0,
        prunedTokenCount: 0,
        updatedAt: nowProvider(),
      },
      { merge: true }
    );
    return { status: "NO_TOKENS", dedupeKey, notificationWritten: true };
  }

  const FCM_MAX_BATCH_SIZE = 500;
  let successCount = 0;
  let failureCount = 0;
  const staleDocIds = [];

  try {
    for (let offset = 0; offset < tokenEntries.length; offset += FCM_MAX_BATCH_SIZE) {
      const chunk = tokenEntries.slice(offset, offset + FCM_MAX_BATCH_SIZE);
      const payload = buildMulticastPayload(
        chunk.map((t) => t.token),
        record,
        dedupeKey
      );
      const response = await messaging.sendEachForMulticast(payload);
      const responses = Array.isArray(response && response.responses) ? response.responses : [];
      responses.forEach((item, index) => {
        if (item && item.success === false) {
          const code = item.error && item.error.code;
          if (isInvalidTokenError(code) && chunk[index]) {
            staleDocIds.push(chunk[index].docId);
          }
        }
      });
      successCount += Number(response && response.successCount) || 0;
      failureCount += Number(response && response.failureCount) || 0;
    }
  } catch (err) {
    await logRef.set(
      {
        status: "RETRYABLE_ERROR",
        errorCode: truncate(err && err.code ? String(err.code) : "UNKNOWN", 80),
        updatedAt: nowProvider(),
      },
      { merge: true }
    );
    throw err;
  }

  if (staleDocIds.length > 0) {
    await Promise.all(
      staleDocIds.map((docId) =>
        db.collection("users").doc(recipientId).collection("fcmTokens").doc(docId).delete()
      )
    );
  }

  const finalStatus =
    failureCount === 0
      ? "SENT"
      : successCount > 0
      ? "PARTIAL_FAILURE"
      : "FAILED";

  await logRef.set(
    {
      status: finalStatus,
      successCount,
      failureCount,
      prunedTokenCount: staleDocIds.length,
      tokenCount: tokenEntries.length,
      updatedAt: nowProvider(),
    },
    { merge: true }
  );

  return {
    status: finalStatus,
    dedupeKey,
    notificationWritten: true,
    successCount,
    failureCount,
    prunedTokenCount: staleDocIds.length,
  };
}

module.exports = {
  DEFAULT_PREFS,
  INVALID_TOKEN_CODES,
  truncate,
  deterministicDedupeKey,
  channelIdForType,
  isAllowedByPreferences,
  isInvalidTokenError,
  sanitizeDisplayName,
  buildNotificationRecord,
  buildMulticastPayload,
  isBlockedBetween,
  loadRecipientPreferences,
  deliverNotification,
};
