/**
 * Pure notification orchestration core for Cloudflare Workers (WebCrypto only).
 * Mirrors AirMate's Build 03G schema, privacy policy, preference rules, and idempotency.
 */

import { sendFcmMulticast } from "./fcm.js";

export const DEFAULT_PREFS = Object.freeze({
  enabled: true,
  messages: true,
  events: true,
  meetups: true,
  friendships: true,
  feedActivity: true,
  accountAndSafety: true,
});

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

const STALE_IN_FLIGHT_MS = 5 * 60_000;

const ALLOWED_TYPES = new Set([
  "EVENT",
  "MEETUP",
  "FRIEND",
  "MESSAGE",
  "FEED",
  "SAFETY",
  "SYSTEM",
]);

export function truncate(value, maxLen) {
  if (typeof value !== "string") return "";
  const compact = value.replace(/\s+/g, " ").trim();
  if (compact.length <= maxLen) return compact;
  return compact.slice(0, Math.max(0, maxLen - 1)).trimEnd() + "…";
}

export function sanitizeDisplayName(name, fallback = "AirMate member") {
  return truncate(name || "", 80) || fallback;
}

export async function deterministicDedupeKey(parts) {
  const normalized = (Array.isArray(parts) ? parts : [String(parts ?? "")])
    .map((p) => String(p ?? "").trim())
    .join("|");
  const digestBuf = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(normalized)
  );
  const bytes = new Uint8Array(digestBuf);
  let hex = "";
  for (let i = 0; i < 16; i += 1) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return `notif_${hex}`;
}

export function channelIdForType(type) {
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

export function isAllowedByPreferences(type, category, prefs) {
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
  if (effective.enabled === false) return false;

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

export function buildNotificationRecord(event, now = new Date()) {
  const upperType = String(event.type || "SYSTEM").toUpperCase();
  const safeType = ALLOWED_TYPES.has(upperType) ? upperType : "SYSTEM";

  // Privacy-safe preview: never leak raw DM text or sensitive report content.
  let rawBody = String(event.body || "");
  if (safeType === "MESSAGE") {
    rawBody = "Sent you a message";
  }

  const record = {
    userId: String(event.recipientId),
    type: safeType,
    title: truncate(event.title || "AirMate Update", 100) || "AirMate Update",
    body: truncate(rawBody, 300),
    read: false,
    createdAt: now,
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

async function isBlockedBetween(firestore, uidA, uidB) {
  if (!uidA || !uidB || uidA === uidB) return false;
  const [aBlocksB, bBlocksA] = await Promise.all([
    firestore.getUserBlock(uidA, uidB),
    firestore.getUserBlock(uidB, uidA),
  ]);
  return Boolean(aBlocksB || bBlocksA);
}

async function claimDeliverySlot(firestore, dedupeKey, metadata, now) {
  const initialDoc = {
    dedupeKey,
    recipientId: metadata.recipientId,
    type: metadata.type,
    category: metadata.category || "",
    status: "IN_FLIGHT",
    attempts: 1,
    createdAt: now,
    updatedAt: now,
  };

  const createRes = await firestore.createDeliveryLogAtomic(dedupeKey, initialDoc);
  if (createRes.created) {
    return { claimed: true };
  }

  // Existing slot: check whether terminal/in-flight (dedupe) or retryable.
  const existing = await firestore.getDeliveryLog(dedupeKey);
  if (!existing) {
    return { claimed: false, previousStatus: "DUPLICATE" };
  }
  const status = String((existing.data && existing.data.status) || "SENT");
  if (TERMINAL_OR_ACTIVE_STATUSES.has(status)) {
    if (status === "IN_FLIGHT") {
      const updatedAtRaw = existing.data && existing.data.updatedAt;
      const updatedAtMs = updatedAtRaw ? Date.parse(String(updatedAtRaw)) : NaN;
      const isStale = Number.isFinite(updatedAtMs) && now.getTime() - updatedAtMs > STALE_IN_FLIGHT_MS;
      if (!isStale) {
        return { claimed: false, previousStatus: status };
      }
    } else {
      return { claimed: false, previousStatus: status };
    }
  }

  // Reclaim RETRYABLE_ERROR using optimistic concurrency (updateTime precondition).
  const patchRes = await firestore.patchDeliveryLog(
    dedupeKey,
    {
      status: "IN_FLIGHT",
      attempts: (Number(existing.data && existing.data.attempts) || 1) + 1,
      updatedAt: now,
    },
    existing.updateTime
  );
  if (!patchRes.updated) {
    return { claimed: false, previousStatus: "IN_FLIGHT" };
  }
  return { claimed: true };
}

export async function deliverVerifiedNotification({
  firestore,
  projectId,
  accessToken,
  event,
  fetchFn = fetch,
  nowProvider = () => new Date(),
  skipBlockCheck = false,
}) {
  if (!event || !event.recipientId) {
    return { status: "INVALID_EVENT", dedupeKey: null };
  }

  const recipientId = String(event.recipientId).trim();
  const actorId = event.actorId ? String(event.actorId).trim() : null;
  const dedupeKey = event.dedupeKey
    ? String(event.dedupeKey).trim()
    : await deterministicDedupeKey([
        event.type,
        event.category,
        recipientId,
        event.targetType,
        event.targetId,
        event.secondaryId,
        actorId,
      ]);

  if (actorId && actorId === recipientId && event.allowSelf !== true) {
    return { status: "SKIPPED_SELF", dedupeKey };
  }

  const isSafety =
    String(event.type || "").toUpperCase() === "SAFETY" ||
    String(event.category || "").toUpperCase() === "ACCOUNT_SECURITY" ||
    String(event.category || "").toUpperCase() === "SAFETY_UPDATE";

  if (!isSafety && typeof firestore.getAccountDeletionRequest === "function") {
    const deletionDoc = await firestore.getAccountDeletionRequest(recipientId);
    const deletionStatus = String(deletionDoc?.data?.status || "").toUpperCase();
    if (deletionStatus === "PENDING" || deletionStatus === "PROCESSING") {
      return { status: "SKIPPED_PENDING_DELETION", dedupeKey };
    }
  }

  if (!skipBlockCheck && !isSafety && actorId) {
    const blocked = await isBlockedBetween(firestore, recipientId, actorId);
    if (blocked) {
      return { status: "SKIPPED_BLOCKED", dedupeKey };
    }
  }

  const prefDoc = await firestore.getNotificationPreferences(recipientId);
  const prefs = prefDoc && prefDoc.data ? { ...DEFAULT_PREFS, ...prefDoc.data } : { ...DEFAULT_PREFS };
  if (!isAllowedByPreferences(event.type, event.category, prefs)) {
    return { status: "SKIPPED_PREF", dedupeKey };
  }

  const now = nowProvider();
  const claim = await claimDeliverySlot(
    firestore,
    dedupeKey,
    {
      recipientId,
      type: String(event.type || "SYSTEM").toUpperCase(),
      category: event.category || "",
    },
    now
  );

  if (!claim.claimed) {
    return {
      status: "DUPLICATE_SKIPPED",
      dedupeKey,
      previousStatus: claim.previousStatus,
    };
  }

  let notificationWritten = false;
  try {
    const record = buildNotificationRecord({ ...event, dedupeKey }, now);
    // Atomic create prevents duplicate Notification Center records even on concurrent retries.
    await firestore.createNotificationAtomic(dedupeKey, record);
    notificationWritten = true;

    const tokenDocs = await firestore.listFcmTokens(recipientId, 10);
    const seenTokens = new Set();
    const tokenEntries = [];
    for (const doc of tokenDocs) {
      const token = doc.data && typeof doc.data.token === "string" ? doc.data.token.trim() : "";
      if (token.length >= 10 && !seenTokens.has(token)) {
        seenTokens.add(token);
        tokenEntries.push({ docId: doc.id, token });
      }
    }

    if (tokenEntries.length === 0) {
      await firestore.patchDeliveryLog(dedupeKey, {
        status: "NO_TOKENS",
        successCount: 0,
        failureCount: 0,
        prunedTokenCount: 0,
        tokenCount: 0,
        updatedAt: nowProvider(),
      });
      console.warn(
        JSON.stringify({
          event: "fcm_no_tokens",
          type: record.type,
          category: record.category || "",
          dedupeKey,
          notificationWritten: true,
        })
      );
      return {
        status: "NO_TOKENS",
        dedupeKey,
        notificationWritten: true,
        tokenCount: 0,
        successCount: 0,
        failureCount: 0,
        errorCodes: ["NO_TOKENS"],
      };
    }

    const sendResult = await sendFcmMulticast({
      projectId,
      accessToken,
      tokenEntries,
      record,
      channelId: channelIdForType(record.type),
      dedupeKey,
      fetchFn,
    });

    if (sendResult.staleDocIds.length > 0) {
      await Promise.all(
        sendResult.staleDocIds.map((docId) => firestore.deleteFcmToken(recipientId, docId))
      );
    }

    let finalStatus = "SENT";
    if (sendResult.failureCount > 0) {
      if (sendResult.successCount > 0) {
        finalStatus = "PARTIAL_FAILURE";
      } else if (sendResult.hadRetryableFailure) {
        finalStatus = "RETRYABLE_ERROR";
      } else {
        finalStatus = "FAILED";
      }
    }

    const safeErrorCodes = Array.isArray(sendResult.errorCodes) ? sendResult.errorCodes : [];
    const logPatch = {
      status: finalStatus,
      successCount: sendResult.successCount,
      failureCount: sendResult.failureCount,
      prunedTokenCount: sendResult.staleDocIds.length,
      tokenCount: tokenEntries.length,
      updatedAt: nowProvider(),
    };
    if (safeErrorCodes.length > 0) {
      logPatch.lastErrorCode = safeErrorCodes[0];
    }
    await firestore.patchDeliveryLog(dedupeKey, logPatch);

    console.log(
      JSON.stringify({
        event: "fcm_send_result",
        type: record.type,
        category: record.category || "",
        status: finalStatus,
        tokenCount: tokenEntries.length,
        successCount: sendResult.successCount,
        failureCount: sendResult.failureCount,
        prunedTokenCount: sendResult.staleDocIds.length,
        errorCodes: safeErrorCodes,
      })
    );

    return {
      status: finalStatus,
      dedupeKey,
      notificationWritten: true,
      tokenCount: tokenEntries.length,
      successCount: sendResult.successCount,
      failureCount: sendResult.failureCount,
      prunedTokenCount: sendResult.staleDocIds.length,
      ...(safeErrorCodes.length > 0 ? { errorCodes: safeErrorCodes } : {}),
      retryable: finalStatus === "RETRYABLE_ERROR",
    };
  } catch (err) {
    const safeCode =
      (err && typeof err.errorCode === "string" && err.errorCode) ||
      (err && Number.isInteger(err.status) ? `HTTP_${err.status}` : "INTERNAL_ERROR");
    try {
      await firestore.patchDeliveryLog(dedupeKey, {
        status: "RETRYABLE_ERROR",
        lastErrorCode: safeCode.slice(0, 48),
        updatedAt: nowProvider(),
      });
    } catch {
      // Do not mask the primary error if rollback patch also fails.
    }
    throw err;
  }
}
