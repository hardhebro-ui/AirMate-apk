/**
 * Server-authoritative 7-Day Account Deletion Grace Period & Recovery Engine for AirMate.
 *
 * Lifecycle states stored strictly server-side in `accountDeletionRequests/{uid}`:
 *   PENDING    -> Grace period active. Auth & user data stay intact; client access blocked by rules + app gate.
 *   RESTORED   -> User cancelled pending deletion before deadline. Normal access restored; UID & data preserved.
 *   PROCESSING -> Deadline elapsed and a worker holds an atomic lease executing bounded cleanup stages.
 *   COMPLETED  -> All required Firestore cleanup stages + Firebase Auth deletion finished.
 *
 * Email notifications are queued durably in `emailOutbox/{eventId}` with idempotency keys,
 * retry backoff, and honest NOT_CONFIGURED reporting when no email provider is configured.
 *
 * Preserved shared/safety collections (never deleted):
 *   friendships, conversations, messages, reports, notificationDeliveryLogs
 */

import {
  parseBooleanFlag,
  parseStrictTimestampMs,
  SubrequestBudget,
} from "./cancelledEventCleanup.js";
import {
  EMAIL_TEMPLATES,
  getEmailProviderConfig,
  isValidEmailAddress,
  sendLifecycleEmail,
} from "./emailProvider.js";
import { parseEventCommentPath, parsePostLikePath } from "./accountCleanup.js";
import { hasValidCachedOAuthToken } from "./googleOAuth.js";
import { IDENTITY_TOOLKIT_SCOPES } from "./firebaseAdminAuth.js";

export const DEFAULT_GRACE_DAYS = 7;
export const MIN_GRACE_DAYS = 1;
export const MAX_GRACE_DAYS = 30;
export const DAY_MS = 24 * 60 * 60 * 1000;
export const REMINDER_WINDOW_MS = 24 * 60 * 60 * 1000;
export const PROCESSING_LEASE_MS = 10 * 60 * 1000;
export const CONFLICT_BACKOFF_MS = 5 * 60 * 1000;
export const EMAIL_WAIT_CONFIG_BACKOFF_MS = 24 * 60 * 60 * 1000;
export const RECENT_AUTH_MAX_AGE_SEC = 900; // 15 minutes
export const MAX_SUBREQUESTS_PER_RUN = 40; // Safety margin below Workers Free 50-subrequest limit
export const RESERVED_FINALIZE_SUBREQUESTS = 5; // Reserves room for outbox email (4) + completion patch (1)
export const MAX_EMAIL_ATTEMPTS = 8;
export const DELETED_MEMBER_NAME = "Deleted member";

const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

export const DELETION_STATUS = Object.freeze({
  NONE: "NONE",
  PENDING: "PENDING",
  PROCESSING: "PROCESSING",
  RESTORED: "RESTORED",
  COMPLETED: "COMPLETED",
});

export const CLEANUP_STAGES = Object.freeze([
  "INVITEE_INVITATIONS",
  "HOST_INVITATIONS",
  "EVENT_COMMENTS",
  "POST_LIKES",
  "POSTS",
  "ACTIVITIES",
  "EVENT_MEMORIES",
  "HOSTED_EVENTS",
  "MEETINGS",
  "FRIENDSHIPS",
  "NOTIFICATIONS",
  "USER_SUBCOLLECTIONS",
  "USER_SINGLETONS",
  "AUTH_USER",
  "DONE",
]);

const EMAIL_BACKOFF_MS = [
  15 * 60 * 1000,
  60 * 60 * 1000,
  4 * 60 * 60 * 1000,
  12 * 60 * 60 * 1000,
  24 * 60 * 60 * 1000,
];

const USER_SUBCOLLECTIONS = [
  "blockedUsers",
  "bookmarks",
  "fcmTokens",
  "notificationPreferences",
];

export class AccountDeletionError extends Error {
  constructor(message, status = 400, errorCode = "DELETION_ERROR", retryable = false) {
    super(message);
    this.name = "AccountDeletionError";
    this.status = status;
    this.errorCode = errorCode;
    this.retryable = retryable;
  }
}

export function resolveGraceDays(rawValue) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === "") {
    return DEFAULT_GRACE_DAYS;
  }
  const str = String(rawValue).trim();
  if (!/^\d+$/.test(str)) return DEFAULT_GRACE_DAYS;
  const parsed = Number.parseInt(str, 10);
  if (!Number.isSafeInteger(parsed) || parsed < MIN_GRACE_DAYS || parsed > MAX_GRACE_DAYS) {
    return DEFAULT_GRACE_DAYS;
  }
  return parsed;
}

export function resolveDeletionConfig(env = {}) {
  return {
    graceEnabled: parseBooleanFlag(env.ACCOUNT_DELETION_GRACE_ENABLED, false),
    processingEnabled: parseBooleanFlag(env.ACCOUNT_DELETION_PROCESSING_ENABLED, false),
    dryRun: parseBooleanFlag(env.ACCOUNT_DELETION_DRY_RUN, true),
    emailDryRun: parseBooleanFlag(env.ACCOUNT_DELETION_EMAIL_DRY_RUN, true),
    graceDays: resolveGraceDays(env.ACCOUNT_DELETION_GRACE_DAYS),
  };
}

function makeRunId(nowMs) {
  const rand = Math.random().toString(36).slice(2, 10);
  return `delrun_${nowMs}_${rand}`;
}

function assertSafeUid(uid) {
  if (typeof uid !== "string" || !SAFE_ID_REGEX.test(uid)) {
    throw new AccountDeletionError("Unauthorized", 401, "INVALID_UID");
  }
  return uid;
}

export function assertRecentAuth(authTime, nowSec) {
  if (
    typeof authTime !== "number" ||
    !Number.isFinite(authTime) ||
    authTime <= 0 ||
    authTime > nowSec + 30 ||
    nowSec - authTime > RECENT_AUTH_MAX_AGE_SEC
  ) {
    throw new AccountDeletionError(
      "Recent sign-in verification is required before requesting account deletion.",
      403,
      "RECENT_LOGIN_REQUIRED"
    );
  }
}

function formatPublicStatus(doc, nowMs) {
  if (!doc || !doc.data) {
    return {
      ok: true,
      status: DELETION_STATUS.NONE,
      serverNow: new Date(nowMs).toISOString(),
      scheduledDeletionAt: null,
      requestedAt: null,
      restoredAt: null,
      completedAt: null,
      remainingSeconds: 0,
      canRestore: false,
      graceDays: DEFAULT_GRACE_DAYS,
    };
  }
  const data = doc.data;
  const status = String(data.status || DELETION_STATUS.NONE).toUpperCase();
  const scheduled = parseStrictTimestampMs(data.scheduledDeletionAt);
  const scheduledMs = scheduled.kind === "VALID" ? scheduled.ms : null;
  const remainingSeconds =
    status === DELETION_STATUS.PENDING && scheduledMs !== null
      ? Math.max(0, Math.floor((scheduledMs - nowMs) / 1000))
      : 0;
  const canRestore =
    status === DELETION_STATUS.PENDING && scheduledMs !== null && nowMs < scheduledMs;

  return {
    ok: true,
    status,
    serverNow: new Date(nowMs).toISOString(),
    requestedAt: data.requestedAt || null,
    scheduledDeletionAt: data.scheduledDeletionAt || null,
    restoredAt: data.restoredAt || null,
    completedAt: data.completedAt || null,
    remainingSeconds,
    canRestore,
    graceDays: typeof data.graceDays === "number" ? data.graceDays : DEFAULT_GRACE_DAYS,
    ...(data.lastErrorCode && status === DELETION_STATUS.PROCESSING
      ? { processingState: "RETRYING" }
      : {}),
  };
}

function outboxEventId(prefix, uid, version) {
  return `${prefix}_${uid}_v${Math.max(1, Number(version) || 1)}`;
}

/**
 * Computes next retry timestamp using bounded exponential backoff.
 */
function nextEmailAttemptIso(nowMs, attempts) {
  const idx = Math.min(Math.max(0, attempts - 1), EMAIL_BACKOFF_MS.length - 1);
  return new Date(nowMs + EMAIL_BACKOFF_MS[idx]).toISOString();
}

/**
 * Shared helper for shared hosted event anonymization matching AirMate's Firestore rules.
 * Preserves legacy CANCELLED backfill and removes stray cancelledAt on non-CANCELLED events.
 */
export function buildSharedEventAnonymizePatch(eventData, nowMs) {
  const rawStatus =
    typeof eventData?.status === "string" && eventData.status.trim()
      ? eventData.status.trim().toUpperCase()
      : "ACTIVE";
  const fieldsToSet = {
    hostName: "Deleted member",
    hasBanner: false,
    updatedAt: new Date(nowMs),
  };
  const fieldPathsToDelete = ["hostPhotoUrl", "bannerUrl"];

  const cancelledAtCheck = parseStrictTimestampMs(eventData?.cancelledAt);
  if (rawStatus === "ACTIVE") {
    fieldsToSet.status = "CANCELLED";
    fieldsToSet.cancelledAt = new Date(nowMs);
  } else if (rawStatus === "CANCELLED") {
    if (cancelledAtCheck.kind !== "VALID") {
      fieldsToSet.cancelledAt = new Date(nowMs);
    }
  } else {
    // COMPLETED or other terminal non-CANCELLED events must never retain stray cancelledAt.
    if (cancelledAtCheck.kind !== "MISSING") {
      fieldPathsToDelete.push("cancelledAt");
    }
  }

  return { fieldsToSet, fieldPathsToDelete };
}

/**
 * Enqueues a durable lifecycle email outbox item idempotently and attempts one immediate send.
 * Returns { outboxId, status, errorCode }.
 */
export async function enqueueAndAttemptEmail({
  firestore,
  env = {},
  eventId,
  uid,
  templateKey,
  toEmail,
  templateData = {},
  nowMs,
  fetchFn = fetch,
  emailDryRun = undefined,
  attemptSend = true,
  budget = null,
}) {
  if (!isValidEmailAddress(toEmail)) {
    return { outboxId: eventId, status: "SKIPPED_NO_EMAIL", errorCode: "NO_VERIFIED_EMAIL" };
  }

  const effectiveEmailDryRun =
    typeof emailDryRun === "boolean"
      ? emailDryRun
      : parseBooleanFlag(env.ACCOUNT_DELETION_EMAIL_DRY_RUN, true);

  const charge = (n = 1) => {
    if (budget && typeof budget.spend === "function") budget.spend(n);
  };

  const nowIso = new Date(nowMs).toISOString();
  charge(1);
  const existing = await firestore.getEmailOutboxItem(eventId);
  if (existing && existing.data) {
    if (existing.data.status === "SENT" || existing.data.status === "FAILED") {
      return {
        outboxId: eventId,
        status: existing.data.status,
        errorCode: existing.data.lastErrorCode || null,
      };
    }
  } else {
    const createPayload = {
      eventId,
      uid,
      templateKey,
      toEmail: toEmail.trim().toLowerCase(),
      templateData,
      status: effectiveEmailDryRun ? "DRY_RUN" : "PENDING",
      attempts: 0,
      lastErrorCode: effectiveEmailDryRun ? "EMAIL_DRY_RUN" : null,
      providerMessageId: null,
      createdAt: new Date(nowMs),
      updatedAt: new Date(nowMs),
      nextAttemptAt: new Date(nowMs),
      sentAt: null,
    };
    charge(1);
    const created = await firestore.createEmailOutboxAtomic(eventId, createPayload);
    if (!created.created) {
      charge(1);
      const refetch = await firestore.getEmailOutboxItem(eventId);
      if (refetch && refetch.data && refetch.data.status === "SENT") {
        return { outboxId: eventId, status: "SENT", errorCode: null };
      }
    }
  }

  if (effectiveEmailDryRun) {
    return { outboxId: eventId, status: "DRY_RUN", errorCode: "EMAIL_DRY_RUN" };
  }

  if (!attemptSend) {
    return { outboxId: eventId, status: "PENDING", errorCode: null };
  }

  charge(1);
  const sendResult = await sendLifecycleEmail({
    env,
    toEmail,
    templateKey,
    data: templateData,
    idempotencyKey: eventId,
    fetchFn,
  });

  const previousAttempts = Number(existing?.data?.attempts) || 0;

  if (sendResult.outcome === "SENT") {
    charge(1);
    await firestore.patchEmailOutbox(eventId, {
      status: "SENT",
      attempts: previousAttempts + 1,
      lastErrorCode: null,
      providerMessageId: sendResult.providerMessageId || null,
      sentAt: new Date(nowMs),
      updatedAt: new Date(nowMs),
      // Scrub recipient email once delivered to minimize retained PII.
      toEmail: null,
    });
    return { outboxId: eventId, status: "SENT", errorCode: null };
  }

  // W-1: NOT_CONFIGURED must NEVER consume finite delivery attempts or mark FAILED.
  if (sendResult.outcome === "NOT_CONFIGURED") {
    charge(1);
    await firestore.patchEmailOutbox(eventId, {
      status: "WAITING_FOR_CONFIGURATION",
      attempts: previousAttempts,
      lastErrorCode: sendResult.errorCode || "EMAIL_PROVIDER_NOT_CONFIGURED",
      updatedAt: new Date(nowMs),
      nextAttemptAt: new Date(nowMs + EMAIL_WAIT_CONFIG_BACKOFF_MS),
    });
    return {
      outboxId: eventId,
      status: "WAITING_FOR_CONFIGURATION",
      errorCode: sendResult.errorCode || "EMAIL_PROVIDER_NOT_CONFIGURED",
      queuedAt: nowIso,
    };
  }

  const attempts = previousAttempts + 1;
  const terminal = !sendResult.retryable || attempts >= MAX_EMAIL_ATTEMPTS;
  charge(1);
  await firestore.patchEmailOutbox(eventId, {
    status: terminal ? "FAILED" : "PENDING",
    attempts,
    lastErrorCode: sendResult.errorCode || "EMAIL_SEND_FAILED",
    updatedAt: new Date(nowMs),
    nextAttemptAt: terminal ? new Date(nowMs) : new Date(nextEmailAttemptIso(nowMs, attempts)),
  });

  return {
    outboxId: eventId,
    status: terminal ? "FAILED" : "PENDING",
    errorCode: sendResult.errorCode || null,
    queuedAt: nowIso,
  };
}

/**
 * Authoritatively resolves the user's email from Firebase Admin Auth (Identity Toolkit).
 * W-4: Never silently swallows lookup errors or falls back to the ID token claim, so missing
 * IAM permissions (roles/firebaseauth.admin) are detected at request acceptance time.
 */
export async function resolveAuthoritativeEmail({ authAdmin, authUid }) {
  if (!authAdmin || typeof authAdmin.lookupAuthUser !== "function") {
    throw new AccountDeletionError(
      "Account identity verification service is not configured.",
      503,
      "AUTH_ADMIN_NOT_CONFIGURED",
      true
    );
  }
  let record;
  try {
    record = await authAdmin.lookupAuthUser(authUid);
  } catch (err) {
    const safeCode =
      (err && typeof err.errorCode === "string" && err.errorCode.replace(/[^A-Z0-9_:]/gi, "_").slice(0, 48)) ||
      "AUTH_ADMIN_LOOKUP_FAILED";
    console.warn(
      JSON.stringify({
        event: "auth_admin_lookup_failed",
        errorCode: safeCode,
      })
    );
    const status = err && Number.isInteger(err.status) ? err.status : 503;
    const retryable = status === 429 || status === 503;
    throw new AccountDeletionError(
      retryable
        ? "Unable to verify your account identity right now. Please try again shortly."
        : "Account identity verification failed due to backend configuration.",
      status,
      safeCode,
      retryable
    );
  }

  if (!record || !isValidEmailAddress(record.email)) {
    throw new AccountDeletionError(
      "A verified email address on your account is required before scheduling deletion.",
      422,
      "AUTHORITATIVE_EMAIL_UNAVAILABLE",
      false
    );
  }
  return record.email.trim().toLowerCase();
}

/**
 * POST /v1/account/deletion/request
 * Creates or idempotently returns a 7-day pending deletion request.
 */
export async function requestAccountDeletion({
  authUid,
  authTime,
  authEmail: _authEmail = null,
  nowMs = Date.now(),
  firestore,
  authAdmin = null,
  env = {},
  fetchFn = fetch,
}) {
  const uid = assertSafeUid(authUid);
  const config = resolveDeletionConfig(env);
  if (!config.graceEnabled) {
    throw new AccountDeletionError(
      "Account deletion requests are temporarily unavailable. Please try again later.",
      503,
      "DELETION_GRACE_DISABLED",
      false
    );
  }

  // W-11: strict numeric auth_time required (never falls back to iat).
  assertRecentAuth(authTime, Math.floor(nowMs / 1000));

  // W-1: Live deletion acceptance requires a configured email provider when emailDryRun is false.
  const emailCfg = getEmailProviderConfig(env);
  if (!config.emailDryRun && !emailCfg.configured) {
    throw new AccountDeletionError(
      "Account deletion email notifications are not configured yet. Please try again later.",
      503,
      emailCfg.reason || "EMAIL_PROVIDER_NOT_CONFIGURED",
      true
    );
  }

  const existing = await firestore.getAccountDeletionRequest(uid);
  if (existing && existing.data) {
    const existingStatus = String(existing.data.status || "").toUpperCase();
    if (existingStatus === DELETION_STATUS.PROCESSING) {
      throw new AccountDeletionError(
        "Your account deletion is already being finalized and can no longer be modified.",
        409,
        "DELETION_ALREADY_PROCESSING",
        false
      );
    }
    if (existingStatus === DELETION_STATUS.PENDING) {
      // Idempotent repeat: preserve original server-authoritative scheduledDeletionAt.
      const statusPayload = formatPublicStatus(existing, nowMs);
      return {
        ...statusPayload,
        alreadyPending: true,
      };
    }
  }

  // W-4: Authoritative Firebase Admin Auth email lookup (fails loudly if IAM/admin is broken).
  const emailSnapshot = await resolveAuthoritativeEmail({ authAdmin, authUid: uid });
  const nextVersion = existing?.data?.requestVersion ? Number(existing.data.requestVersion) + 1 : 1;
  const scheduledDeletionAtMs = nowMs + config.graceDays * DAY_MS;
  const requestedAtIso = new Date(nowMs).toISOString();
  const scheduledDeletionAtIso = new Date(scheduledDeletionAtMs).toISOString();

  const newDoc = {
    uid,
    status: DELETION_STATUS.PENDING,
    requestVersion: nextVersion,
    graceDays: config.graceDays,
    requestedAt: new Date(nowMs),
    scheduledDeletionAt: new Date(scheduledDeletionAtMs),
    restoredAt: null,
    cancelledAt: null,
    completedAt: null,
    reminderSentAt: null,
    processingStartedAt: null,
    processingLeaseOwner: null,
    processingLeaseUntil: null,
    attemptCount: 0,
    lastErrorCode: null,
    currentStage: CLEANUP_STAGES[0],
    stageCursor: null,
    processingRetryAfter: null,
    emailSnapshot: emailSnapshot || null,
    finalEmailSentAt: null,
    authDeletedAt: null,
    cleanupSummary: {
      inviteeInvitations: 0,
      hostInvitations: 0,
      eventComments: 0,
      postLikes: 0,
      posts: 0,
      activities: 0,
      eventMemories: 0,
      soloEventsDeleted: 0,
      sharedEventsAnonymized: 0,
      meetingsUpdatedOrDeleted: 0,
      friendshipsScrubbed: 0,
      notifications: 0,
      userSubDocs: 0,
      userSingletons: 0,
    },
    updatedAt: new Date(nowMs),
  };

  let persistedDoc;
  if (!existing) {
    const created = await firestore.createAccountDeletionRequestAtomic(uid, newDoc);
    if (!created.created) {
      // Concurrent request race: re-read authoritative state instead of overwriting deadline.
      const raced = await firestore.getAccountDeletionRequest(uid);
      if (raced && raced.data && raced.data.status === DELETION_STATUS.PROCESSING) {
        throw new AccountDeletionError(
          "Your account deletion is already being finalized.",
          409,
          "DELETION_ALREADY_PROCESSING",
          false
        );
      }
      if (raced && raced.data && raced.data.status === DELETION_STATUS.PENDING) {
        return {
          ...formatPublicStatus(raced, nowMs),
          alreadyPending: true,
        };
      }
      throw new AccountDeletionError(
        "Unable to schedule account deletion right now. Please try again.",
        409,
        "DELETION_REQUEST_CONFLICT",
        true
      );
    }
    persistedDoc = {
      id: uid,
      data: {
        ...newDoc,
        requestedAt: requestedAtIso,
        scheduledDeletionAt: scheduledDeletionAtIso,
      },
    };
  } else {
    const patched = await firestore.patchAccountDeletionRequest(
      uid,
      newDoc,
      existing.updateTime || null
    );
    if (!patched.updated || patched.conflict) {
      const raced = await firestore.getAccountDeletionRequest(uid);
      if (raced && raced.data && raced.data.status === DELETION_STATUS.PENDING) {
        return {
          ...formatPublicStatus(raced, nowMs),
          alreadyPending: true,
        };
      }
      throw new AccountDeletionError(
        "Account deletion status changed. Please try again.",
        409,
        "DELETION_REQUEST_CONFLICT",
        true
      );
    }
    persistedDoc = {
      id: uid,
      data: {
        ...newDoc,
        requestedAt: requestedAtIso,
        scheduledDeletionAt: scheduledDeletionAtIso,
      },
    };
  }

  let emailStatus = "SKIPPED_NO_EMAIL";
  if (emailSnapshot) {
    try {
      const mail = await enqueueAndAttemptEmail({
        firestore,
        env,
        eventId: outboxEventId("delreq", uid, nextVersion),
        uid,
        templateKey: EMAIL_TEMPLATES.DELETION_REQUESTED,
        toEmail: emailSnapshot,
        templateData: { scheduledDeletionAt: scheduledDeletionAtIso },
        nowMs,
        fetchFn,
        attemptSend: !config.emailDryRun,
        emailDryRun: config.emailDryRun,
      });
      emailStatus = mail.status;
    } catch {
      emailStatus = "QUEUED_RETRYABLE";
    }
  }

  return {
    ...formatPublicStatus(persistedDoc, nowMs),
    alreadyPending: false,
    emailStatus,
  };
}

/**
 * GET /v1/account/deletion/status
 */
export async function getAccountDeletionStatus({ authUid, nowMs = Date.now(), firestore }) {
  const uid = assertSafeUid(authUid);
  const doc = await firestore.getAccountDeletionRequest(uid);
  return formatPublicStatus(doc, nowMs);
}

/**
 * POST /v1/account/deletion/cancel (Restore My Account)
 * Uses atomic currentDocument.updateTime precondition so it can never race past PROCESSING.
 */
export async function cancelAccountDeletion({
  authUid,
  nowMs = Date.now(),
  firestore,
  env = {},
  fetchFn = fetch,
}) {
  const uid = assertSafeUid(authUid);
  const config = resolveDeletionConfig(env);
  const existing = await firestore.getAccountDeletionRequest(uid);
  if (!existing || !existing.data) {
    throw new AccountDeletionError(
      "No pending account deletion request was found for this account.",
      404,
      "DELETION_REQUEST_NOT_FOUND",
      false
    );
  }

  const currentStatus = String(existing.data.status || "").toUpperCase();
  if (currentStatus === DELETION_STATUS.RESTORED) {
    return {
      ...formatPublicStatus(existing, nowMs),
      alreadyRestored: true,
    };
  }
  if (currentStatus === DELETION_STATUS.COMPLETED) {
    throw new AccountDeletionError(
      "This account has already been permanently deleted.",
      409,
      "DELETION_ALREADY_COMPLETED",
      false
    );
  }
  if (currentStatus === DELETION_STATUS.PROCESSING) {
    throw new AccountDeletionError(
      "This account is currently being permanently deleted and can no longer be restored.",
      409,
      "DELETION_ALREADY_PROCESSING",
      false
    );
  }

  const scheduled = parseStrictTimestampMs(existing.data.scheduledDeletionAt);
  if (scheduled.kind !== "VALID" || nowMs >= scheduled.ms) {
    throw new AccountDeletionError(
      "The 7-day recovery window has expired and this account can no longer be restored.",
      409,
      "DELETION_GRACE_EXPIRED",
      false
    );
  }

  const restoredAtIso = new Date(nowMs).toISOString();
  const patchResult = await firestore.patchAccountDeletionRequest(
    uid,
    {
      status: DELETION_STATUS.RESTORED,
      restoredAt: new Date(nowMs),
      cancelledAt: new Date(nowMs),
      processingLeaseOwner: null,
      processingLeaseUntil: null,
      lastErrorCode: null,
      updatedAt: new Date(nowMs),
    },
    existing.updateTime || null
  );

  if (!patchResult.updated || patchResult.conflict) {
    // Re-read authoritative state so we return the exact reason restoration lost the race.
    const latest = await firestore.getAccountDeletionRequest(uid);
    const latestStatus = String(latest?.data?.status || "").toUpperCase();
    if (latestStatus === DELETION_STATUS.RESTORED) {
      return {
        ...formatPublicStatus(latest, nowMs),
        alreadyRestored: true,
      };
    }
    if (latestStatus === DELETION_STATUS.PROCESSING) {
      throw new AccountDeletionError(
        "This account is currently being permanently deleted and can no longer be restored.",
        409,
        "DELETION_ALREADY_PROCESSING",
        false
      );
    }
    if (latestStatus === DELETION_STATUS.COMPLETED) {
      throw new AccountDeletionError(
        "This account has already been permanently deleted.",
        409,
        "DELETION_ALREADY_COMPLETED",
        false
      );
    }
    throw new AccountDeletionError(
      "Could not restore your account right now due to a concurrent update. Please try again.",
      409,
      "RESTORE_CONFLICT",
      true
    );
  }

  const version = Number(existing.data.requestVersion) || 1;
  const emailSnapshot = existing.data.emailSnapshot || null;
  let emailStatus = "SKIPPED_NO_EMAIL";
  if (isValidEmailAddress(emailSnapshot)) {
    try {
      const mail = await enqueueAndAttemptEmail({
        firestore,
        env,
        eventId: outboxEventId("delres", uid, version),
        uid,
        templateKey: EMAIL_TEMPLATES.ACCOUNT_RESTORED,
        toEmail: emailSnapshot,
        templateData: { restoredAt: restoredAtIso },
        nowMs,
        fetchFn,
        attemptSend: !config.emailDryRun,
        emailDryRun: config.emailDryRun,
      });
      emailStatus = mail.status;
    } catch {
      emailStatus = "QUEUED_RETRYABLE";
    }
  }

  return {
    ...formatPublicStatus(
      {
        id: uid,
        data: {
          ...existing.data,
          status: DELETION_STATUS.RESTORED,
          restoredAt: restoredAtIso,
        },
      },
      nowMs
    ),
    alreadyRestored: false,
    emailStatus,
  };
}

/**
 * Atomically claims a due PENDING request or an expired-lease PROCESSING request.
 * Returns { claimed: true, doc } or { claimed: false, reason }.
 */
export async function claimDeletionRequestForProcessing({ firestore, candidate, nowMs, runId }) {
  if (!candidate || !candidate.id || !candidate.data) {
    return { claimed: false, reason: "INVALID_CANDIDATE" };
  }
  const uid = candidate.id;
  const data = candidate.data;
  const status = String(data.status || "").toUpperCase();
  const scheduled = parseStrictTimestampMs(data.scheduledDeletionAt);
  if (scheduled.kind !== "VALID" || nowMs < scheduled.ms) {
    return { claimed: false, reason: "NOT_DUE" };
  }

  if (status === DELETION_STATUS.PROCESSING) {
    const lease = parseStrictTimestampMs(data.processingLeaseUntil);
    if (lease.kind === "VALID" && lease.ms > nowMs) {
      return { claimed: false, reason: "LEASE_ACTIVE" };
    }
  } else if (status !== DELETION_STATUS.PENDING) {
    return { claimed: false, reason: "WRONG_STATUS" };
  }

  // Re-fetch with updateTime if the list query did not include updateTime.
  let current = candidate;
  if (!current.updateTime) {
    current = await firestore.getAccountDeletionRequest(uid);
    if (!current || !current.data) return { claimed: false, reason: "MISSING" };
    const latestStatus = String(current.data.status || "").toUpperCase();
    if (latestStatus === DELETION_STATUS.PROCESSING) {
      const latestLease = parseStrictTimestampMs(current.data.processingLeaseUntil);
      if (latestLease.kind === "VALID" && latestLease.ms > nowMs) {
        return { claimed: false, reason: "LEASE_ACTIVE" };
      }
    } else if (latestStatus !== DELETION_STATUS.PENDING) {
      return { claimed: false, reason: "WRONG_STATUS" };
    }
  }

  const leaseUntilMs = nowMs + PROCESSING_LEASE_MS;
  const nextAttempt = (Number(current.data.attemptCount) || 0) + 1;
  const patchFields = {
    status: DELETION_STATUS.PROCESSING,
    processingLeaseOwner: runId,
    processingLeaseUntil: new Date(leaseUntilMs),
    processingStartedAt: current.data.processingStartedAt
      ? new Date(parseStrictTimestampMs(current.data.processingStartedAt).ms || nowMs)
      : new Date(nowMs),
    attemptCount: nextAttempt,
    updatedAt: new Date(nowMs),
  };

  const res = await firestore.patchAccountDeletionRequest(
    uid,
    patchFields,
    current.updateTime || null
  );
  if (!res.updated || res.conflict) {
    return { claimed: false, reason: "CONFLICT" };
  }

  return {
    claimed: true,
    doc: {
      id: uid,
      data: {
        ...current.data,
        ...patchFields,
        processingLeaseUntil: new Date(leaseUntilMs).toISOString(),
      },
    },
  };
}

/**
 * Executes one bounded step of the active cleanup stage for a claimed account.
 * Returns { stageAdvanced: boolean, nextStage: string, summaryDelta: object, hasMoreWork: boolean }.
 */
async function executeCleanupStageStep({
  stage,
  stageCursor = null,
  uid,
  firestore,
  authAdmin,
  env = {},
  budget,
  nowMs,
}) {
  const delta = {};
  const nextStageOf = (s) => {
    const idx = CLEANUP_STAGES.indexOf(s);
    return idx >= 0 && idx + 1 < CLEANUP_STAGES.length ? CLEANUP_STAGES[idx + 1] : "DONE";
  };

  switch (stage) {
    case "INVITEE_INVITATIONS": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listEventInvitationsForInvitee(uid, 20);
      const paths = docs
        .filter((d) => d && SAFE_ID_REGEX.test(d.id) && d.data?.inviteeId === uid)
        .map((d) => `eventInvitations/${d.id}`);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.inviteeInvitations = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "HOST_INVITATIONS": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listEventInvitationsForHost(uid, 20);
      const paths = docs
        .filter((d) => d && SAFE_ID_REGEX.test(d.id) && d.data?.hostId === uid)
        .map((d) => `eventInvitations/${d.id}`);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.hostInvitations = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "EVENT_COMMENTS": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listEventCommentsByAuthor(uid, 20);
      const paths = docs
        .filter((d) => d && d.data?.authorId === uid && parseEventCommentPath(d.path) !== null)
        .map((d) => d.path);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.eventComments = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "POST_LIKES": {
      if (!budget.canSpendWork(3)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listPostLikesByUser(uid, 8);
      let removedCount = 0;
      let processedAll = true;
      for (const d of docs) {
        if (!d || d.data?.userId !== uid) continue;
        const parsed = parsePostLikePath(d.path, uid);
        if (!parsed) continue;
        if (!budget.canSpendWork(2)) {
          processedAll = false;
          break;
        }
        budget.spend(2); // getPost + commit
        const removed = await firestore.deletePostLikeAndDecrementCount(parsed.postId, uid);
        if (removed) removedCount += 1;
      }
      if (removedCount > 0) delta.postLikes = removedCount;
      const more = !processedAll || docs.length >= 8;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "POSTS": {
      if (!budget.canSpendWork(3)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const posts = await firestore.listPostsByAuthor(uid, 5);
      let deletedPosts = 0;
      let hasMore = false;
      for (const post of posts) {
        if (!post || !SAFE_ID_REGEX.test(post.id) || post.data?.authorId !== uid) continue;
        if (!budget.canSpendWork(3)) {
          hasMore = true;
          break;
        }
        budget.spend(1);
        const likes = await firestore.listPostLikesPage(post.id, 20);
        const likePaths = likes
          .filter((l) => l && SAFE_ID_REGEX.test(l.id))
          .map((l) => `posts/${post.id}/likes/${l.id}`);
        if (likePaths.length > 0) {
          budget.spend(1);
          await firestore.commitAccountDeletionDeletes(likePaths);
        }
        if (likes.length >= 20) {
          hasMore = true;
          break;
        }
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes([`posts/${post.id}`]);
        deletedPosts += 1;
      }
      if (deletedPosts > 0) delta.posts = deletedPosts;
      const more = hasMore || posts.length >= 5;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "ACTIVITIES": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listActivitiesByCreator(uid, 20);
      const paths = docs
        .filter((d) => d && SAFE_ID_REGEX.test(d.id) && d.data?.creatorId === uid)
        .map((d) => `activities/${d.id}`);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.activities = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "EVENT_MEMORIES": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listEventMemoriesByAuthor(uid, 20);
      const paths = docs
        .filter((d) => d && SAFE_ID_REGEX.test(d.id) && d.data?.authorId === uid)
        .map((d) => `eventMemories/${d.id}`);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.eventMemories = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "HOSTED_EVENTS": {
      // B-1 + W-6: Durable __name__ ASC cursor pagination + strict updateTime conflict handling.
      if (!budget.canSpendWork(5)) {
        return { stageAdvanced: false, nextStage: stage, nextCursor: stageCursor, delta, hasMoreWork: true };
      }
      budget.spend(1);
      const events = await firestore.listEventsByHost(uid, 3, stageCursor);
      let soloDeleted = 0;
      let sharedAnonymized = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;

      for (const ev of events) {
        if (!ev || !SAFE_ID_REGEX.test(ev.id) || ev.data?.hostId !== uid) {
          if (ev && SAFE_ID_REGEX.test(ev.id)) lastCursor = ev.id;
          continue;
        }
        if (!budget.canSpendWork(5)) {
          hasMore = true;
          break;
        }
        budget.spend(1);
        const approved = await firestore.listApprovedEventAttendees(ev.id, 2);
        const hasOtherApprovedAttendee = approved.some((a) => a && a.id !== uid);
        const attendeeCount = Number(ev.data?.attendeeCount) || 0;
        const isShared = attendeeCount > 1 || hasOtherApprovedAttendee;

        if (isShared) {
          // Delete banner first if present, then anonymize parent event doc with updateTime CAS.
          budget.spend(1);
          await firestore.deleteEventBanner(ev.id);
          const { fieldsToSet, fieldPathsToDelete } = buildSharedEventAnonymizePatch(ev.data, nowMs);
          budget.spend(1);
          const res = await firestore.anonymizeSharedEvent(
            ev.id,
            fieldsToSet,
            fieldPathsToDelete,
            ev.updateTime || null
          );
          if (res && res.conflict) {
            // Do NOT increment count or advance cursor past a conflicted event.
            hasMore = true;
            conflictErrorCode = "EVENT_ANONYMIZE_CONFLICT";
            break;
          }
          if (res && res.updated) {
            sharedAnonymized += 1;
          }
          lastCursor = ev.id;
        } else {
          // Solo event: remove child docs and banner before deleting the event doc.
          budget.spend(1);
          const attendees = await firestore.listEventAttendeesPage(ev.id, 20);
          budget.spend(1);
          const comments = await firestore.listEventCommentsPage(ev.id, 20);
          budget.spend(1);
          const invites = await firestore.listEventInvitationsByEventId(ev.id, 20);
          const childPaths = [
            ...attendees.filter((d) => SAFE_ID_REGEX.test(d.id)).map((d) => `events/${ev.id}/attendees/${d.id}`),
            ...comments.filter((d) => SAFE_ID_REGEX.test(d.id)).map((d) => `events/${ev.id}/comments/${d.id}`),
            ...invites.filter((d) => SAFE_ID_REGEX.test(d.id)).map((d) => `eventInvitations/${d.id}`),
          ];
          if (childPaths.length > 0 && budget.canSpendWork(1)) {
            budget.spend(1);
            await firestore.commitAccountDeletionDeletes(childPaths);
          }
          if (attendees.length >= 20 || comments.length >= 20 || invites.length >= 20) {
            hasMore = true;
            break;
          }
          if (!budget.canSpendWork(2)) {
            hasMore = true;
            break;
          }
          budget.spend(1);
          await firestore.deleteEventBanner(ev.id);
          budget.spend(1);
          await firestore.commitAccountDeletionDeletes([`events/${ev.id}`]);
          soloDeleted += 1;
          lastCursor = ev.id;
        }
      }

      if (soloDeleted > 0) delta.soloEventsDeleted = soloDeleted;
      if (sharedAnonymized > 0) delta.sharedEventsAnonymized = sharedAnonymized;
      const more = hasMore || events.length >= 3;
      return {
        stageAdvanced: !more,
        nextStage: more ? stage : nextStageOf(stage),
        nextCursor: more ? lastCursor : null,
        conflictErrorCode,
        delta,
        hasMoreWork: more,
      };
    }

    case "MEETINGS": {
      // B-2 + W-8: Durable __name__ ASC cursor pagination, updateTime CAS, and cached name scrubbing.
      if (!budget.canSpendWork(2)) {
        return { stageAdvanced: false, nextStage: stage, nextCursor: stageCursor, delta, hasMoreWork: true };
      }
      budget.spend(1);
      const meetings = await firestore.listMeetingsForParticipant(uid, 15, stageCursor);
      let updatedCount = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;
      const nowIso = new Date(nowMs).toISOString();

      for (const m of meetings) {
        if (!m || !SAFE_ID_REGEX.test(m.id)) continue;
        const data = m.data || {};
        const participants = Array.isArray(data.participantUids) ? data.participantUids : [];
        if (!participants.includes(uid)) {
          lastCursor = m.id;
          continue;
        }
        const status = String(data.status || "").toUpperCase();
        const ownNameField =
          data.requesterId === uid
            ? "requesterName"
            : data.hostId === uid
            ? "hostName"
            : null;
        const needsNameScrub =
          ownNameField !== null &&
          typeof data[ownNameField] === "string" &&
          data[ownNameField].trim().length > 0 &&
          data[ownNameField] !== DELETED_MEMBER_NAME;
        const identityPatch = needsNameScrub ? { [ownNameField]: DELETED_MEMBER_NAME } : {};

        if (status === "PENDING") {
          if (data.requesterId === uid) {
            if (!budget.canSpendWork(1)) {
              hasMore = true;
              break;
            }
            budget.spend(1);
            await firestore.commitAccountDeletionDeletes([`meetings/${m.id}`]);
            updatedCount += 1;
            lastCursor = m.id;
          } else if (data.hostId === uid) {
            if (!budget.canSpendWork(1)) {
              hasMore = true;
              break;
            }
            budget.spend(1);
            const res = await firestore.updateMeetingForDeletion(
              m.id,
              "DECLINED",
              nowIso,
              m.updateTime || null,
              identityPatch
            );
            if (res && res.conflict) {
              hasMore = true;
              conflictErrorCode = "MEETING_UPDATE_CONFLICT";
              break;
            }
            if (res && res.updated) updatedCount += 1;
            lastCursor = m.id;
          } else {
            lastCursor = m.id;
          }
        } else if (status === "ACCEPTED" || status === "IN_PROGRESS") {
          if (!budget.canSpendWork(1)) {
            hasMore = true;
            break;
          }
          budget.spend(1);
          const res = await firestore.updateMeetingForDeletion(
            m.id,
            "CANCELLED",
            nowIso,
            m.updateTime || null,
            identityPatch
          );
          if (res && res.conflict) {
            hasMore = true;
            conflictErrorCode = "MEETING_UPDATE_CONFLICT";
            break;
          }
          if (res && res.updated) updatedCount += 1;
          lastCursor = m.id;
        } else if (needsNameScrub && typeof firestore.scrubMeetingIdentityFields === "function") {
          // Terminal meeting preserved for shared history, but deleted user's cached name is scrubbed.
          if (!budget.canSpendWork(1)) {
            hasMore = true;
            break;
          }
          budget.spend(1);
          const res = await firestore.scrubMeetingIdentityFields(
            m.id,
            identityPatch,
            nowIso,
            m.updateTime || null
          );
          if (res && res.conflict) {
            hasMore = true;
            conflictErrorCode = "MEETING_SCRUB_CONFLICT";
            break;
          }
          if (res && res.updated) updatedCount += 1;
          lastCursor = m.id;
        } else {
          lastCursor = m.id;
        }
      }

      if (updatedCount > 0) delta.meetingsUpdatedOrDeleted = updatedCount;
      const more = hasMore || meetings.length >= 15;
      return {
        stageAdvanced: !more,
        nextStage: more ? stage : nextStageOf(stage),
        nextCursor: more ? lastCursor : null,
        conflictErrorCode,
        delta,
        hasMoreWork: more,
      };
    }

    case "FRIENDSHIPS": {
      // W-8: Preserve verified friendship docs & UIDs while scrubbing deleted user's cached display name.
      if (typeof firestore.listFriendshipsForParticipant !== "function") {
        return { stageAdvanced: true, nextStage: nextStageOf(stage), nextCursor: null, delta, hasMoreWork: false };
      }
      if (!budget.canSpendWork(2)) {
        return { stageAdvanced: false, nextStage: stage, nextCursor: stageCursor, delta, hasMoreWork: true };
      }
      budget.spend(1);
      const friendships = await firestore.listFriendshipsForParticipant(uid, 15, stageCursor);
      let scrubbedCount = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;
      const nowIso = new Date(nowMs).toISOString();

      for (const fr of friendships) {
        if (!fr || !SAFE_ID_REGEX.test(fr.id)) continue;
        const data = fr.data || {};
        const patch = {};
        if (
          data.requesterId === uid &&
          typeof data.requesterName === "string" &&
          data.requesterName.trim().length > 0 &&
          data.requesterName !== DELETED_MEMBER_NAME
        ) {
          patch.requesterName = DELETED_MEMBER_NAME;
        }
        if (
          data.recipientId === uid &&
          typeof data.recipientName === "string" &&
          data.recipientName.trim().length > 0 &&
          data.recipientName !== DELETED_MEMBER_NAME
        ) {
          patch.recipientName = DELETED_MEMBER_NAME;
        }
        if (Object.keys(patch).length > 0 && typeof firestore.scrubFriendshipIdentityFields === "function") {
          if (!budget.canSpendWork(1)) {
            hasMore = true;
            break;
          }
          budget.spend(1);
          const res = await firestore.scrubFriendshipIdentityFields(
            fr.id,
            patch,
            nowIso,
            fr.updateTime || null
          );
          if (res && res.conflict) {
            hasMore = true;
            conflictErrorCode = "FRIENDSHIP_SCRUB_CONFLICT";
            break;
          }
          if (res && res.updated) scrubbedCount += 1;
        }
        lastCursor = fr.id;
      }

      if (scrubbedCount > 0) delta.friendshipsScrubbed = scrubbedCount;
      const more = hasMore || friendships.length >= 15;
      return {
        stageAdvanced: !more,
        nextStage: more ? stage : nextStageOf(stage),
        nextCursor: more ? lastCursor : null,
        conflictErrorCode,
        delta,
        hasMoreWork: more,
      };
    }

    case "NOTIFICATIONS": {
      if (!budget.canSpendWork(2)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const docs = await firestore.listNotificationsForUser(uid, 20);
      const paths = docs
        .filter((d) => d && SAFE_ID_REGEX.test(d.id) && d.data?.userId === uid)
        .map((d) => `notifications/${d.id}`);
      if (paths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(paths);
        delta.notifications = paths.length;
      }
      const more = docs.length >= 20;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "USER_SUBCOLLECTIONS": {
      if (!budget.canSpendWork(5)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      const allPaths = [];
      let more = false;
      for (const sub of USER_SUBCOLLECTIONS) {
        budget.spend(1);
        const docs = await firestore.listUserSubcollectionPage(uid, sub, 20);
        for (const d of docs) {
          if (d && SAFE_ID_REGEX.test(d.id)) {
            allPaths.push(`users/${uid}/${sub}/${d.id}`);
          }
        }
        if (docs.length >= 20) more = true;
      }
      if (allPaths.length > 0) {
        budget.spend(1);
        await firestore.commitAccountDeletionDeletes(allPaths);
        delta.userSubDocs = allPaths.length;
      }
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "USER_SINGLETONS": {
      if (!budget.canSpendWork(3)) return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      budget.spend(1);
      const usernames = await firestore.listUsernamesForUser(uid, 10);
      const usernamePaths = usernames
        .filter((d) => d && d.id && d.data?.userId === uid)
        .map((d) => `usernames/${d.id}`);
      const singletonPaths = [
        `userAvailability/${uid}`,
        `profileImages/${uid}`,
        ...usernamePaths,
        `publicProfiles/${uid}`,
        `users/${uid}`,
      ];
      budget.spend(1);
      await firestore.commitAccountDeletionDeletes(singletonPaths);
      delta.userSingletons = singletonPaths.length;
      const more = usernames.length >= 10;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), delta, hasMoreWork: more };
    }

    case "AUTH_USER": {
      // Strictly runs ONLY after all Firestore data cleanup stages succeed.
      const tokenCached = hasValidCachedOAuthToken({
        serviceAccountJson: env && env.AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON,
        scopes: IDENTITY_TOOLKIT_SCOPES,
        nowMs,
      });
      const requiredSubrequests = tokenCached ? 1 : 2;
      if (!budget.canSpendWork(requiredSubrequests)) {
        return { stageAdvanced: false, nextStage: stage, delta, hasMoreWork: true };
      }
      if (!authAdmin || typeof authAdmin.deleteAuthUser !== "function") {
        throw new AccountDeletionError(
          "Firebase Admin Auth client is not configured.",
          503,
          "AUTH_ADMIN_NOT_CONFIGURED",
          true
        );
      }
      budget.spend(requiredSubrequests);
      await authAdmin.deleteAuthUser(uid);
      return { stageAdvanced: true, nextStage: "DONE", nextCursor: null, delta, hasMoreWork: false };
    }

    case "DONE":
    default:
      return { stageAdvanced: true, nextStage: "DONE", nextCursor: null, delta, hasMoreWork: false };
  }
}

function mergeCleanupSummary(existingSummary = {}, delta = {}) {
  const out = { ...(existingSummary || {}) };
  for (const [k, v] of Object.entries(delta || {})) {
    out[k] = (Number(out[k]) || 0) + (Number(v) || 0);
  }
  return out;
}

/**
 * Scheduled processor invoked by Cloudflare Cron Trigger.
 * Handles:
 *   1. 24-hour reminder emails for PENDING requests entering the final 24h window.
 *   2. Due permanent account deletion processing (atomic claim -> bounded stages -> Auth last -> COMPLETED).
 *   3. Email outbox retry draining with exponential backoff.
 */
export async function runScheduledAccountDeletion({
  firestore,
  authAdmin = null,
  env = {},
  nowMs = Date.now(),
  fetchFn = fetch,
  maxSubrequests = MAX_SUBREQUESTS_PER_RUN,
  initialSubrequestsUsed = 0,
}) {
  const config = resolveDeletionConfig(env);
  const report = {
    ok: true,
    graceEnabled: config.graceEnabled,
    processingEnabled: config.processingEnabled,
    dryRun: config.dryRun,
    emailDryRun: config.emailDryRun,
    remindersDue: 0,
    remindersSent: 0,
    deletionsDue: 0,
    deletionsClaimed: 0,
    deletionsCompleted: 0,
    deletionsPartial: 0,
    outboxRetried: 0,
    outboxSent: 0,
    errors: [],
    subrequestsUsed: 0,
  };

  if (!config.graceEnabled && !config.processingEnabled) {
    return { ...report, status: "DISABLED" };
  }

  const budget = new SubrequestBudget(
    maxSubrequests,
    config.dryRun ? 0 : RESERVED_FINALIZE_SUBREQUESTS
  );
  budget.used = Math.max(0, Number(initialSubrequestsUsed) || 0);
  const runId = makeRunId(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const emailCfg = getEmailProviderConfig(env);

  // 1. Check 24-hour reminder window using an unstarved range query (scheduledDeletionAt > now AND <= now+24h).
  if (config.graceEnabled && budget.canSpendWork(1)) {
    try {
      const reminderCutoffIso = new Date(nowMs + REMINDER_WINDOW_MS).toISOString();
      let reminderCursor = null;
      for (let page = 0; page < 4 && budget.canSpendWork(1); page += 1) {
        budget.spend(1);
        const pendingSoon =
          typeof firestore.listPendingDeletionRemindersInWindow === "function"
            ? await firestore.listPendingDeletionRemindersInWindow(
                nowIso,
                reminderCutoffIso,
                5,
                reminderCursor
              )
            : (await firestore.listAccountDeletionRequestsByStatusBefore(
                DELETION_STATUS.PENDING,
                reminderCutoffIso,
                20
              )).filter((req) => {
                const s = parseStrictTimestampMs(req?.data?.scheduledDeletionAt);
                return s.kind === "VALID" && s.ms > nowMs;
              });

        for (const req of pendingSoon) {
          if (!req || !req.data) continue;
          const scheduled = parseStrictTimestampMs(req.data.scheduledDeletionAt);
          if (scheduled.kind !== "VALID" || scheduled.ms <= nowMs) continue;
          if (req.data.reminderSentAt) continue;

          report.remindersDue += 1;
          // Separate email dry-run from deletion dry-run: only skip sending when emailDryRun is true.
          if (config.emailDryRun) continue;
          if (!budget.canSpendWork(5)) break;

          const version = Number(req.data.requestVersion) || 1;
          const email = req.data.emailSnapshot || null;
          if (isValidEmailAddress(email)) {
            const mail = await enqueueAndAttemptEmail({
              firestore,
              env,
              eventId: outboxEventId("delrem24", req.id, version),
              uid: req.id,
              templateKey: EMAIL_TEMPLATES.DELETION_REMINDER_24H,
              toEmail: email,
              templateData: { scheduledDeletionAt: req.data.scheduledDeletionAt },
              nowMs,
              fetchFn,
              emailDryRun: config.emailDryRun,
              attemptSend: true,
              budget,
            });
            // W-1: Never mark reminderSentAt when unconfigured, dry-run, or failed.
            if (mail.status === "SENT" || mail.status === "PENDING") {
              budget.spend(1);
              await firestore.patchAccountDeletionRequest(req.id, {
                reminderSentAt: new Date(nowMs),
                updatedAt: new Date(nowMs),
              });
              if (mail.status === "SENT") report.remindersSent += 1;
            }
          } else {
            budget.spend(1);
            await firestore.patchAccountDeletionRequest(req.id, {
              reminderSentAt: new Date(nowMs),
              updatedAt: new Date(nowMs),
            });
          }
        }

        if (pendingSoon.length < 5 || !budget.canSpendWork(1)) break;
        const last = pendingSoon[pendingSoon.length - 1];
        if (!last || !last.id || !last.data?.scheduledDeletionAt) break;
        reminderCursor = { id: last.id, scheduledDeletionAt: last.data.scheduledDeletionAt };
      }
    } catch (err) {
      report.errors.push({
        phase: "REMINDERS",
        errorCode: err?.errorCode || "REMINDER_QUERY_FAILED",
      });
    }
  }

  // 2. Process due permanent account deletions (only when processingEnabled === true).
  if (config.processingEnabled && budget.canSpendWork(1)) {
    try {
      const candidates = [];

      // First look for expired-lease PROCESSING jobs so crashed runs always finish first.
      budget.spend(1);
      const processingJobs = await firestore.listAccountDeletionRequestsByStatus(
        DELETION_STATUS.PROCESSING,
        10
      );
      for (const job of processingJobs) {
        const retryAfter = parseStrictTimestampMs(job?.data?.processingRetryAfter);
        if (retryAfter.kind === "VALID" && retryAfter.ms > nowMs) continue;
        const lease = parseStrictTimestampMs(job?.data?.processingLeaseUntil);
        if (lease.kind !== "VALID" || lease.ms <= nowMs) {
          candidates.push(job);
        }
      }

      // Then look for due PENDING requests.
      if (candidates.length === 0 && budget.canSpendWork(1)) {
        budget.spend(1);
        const duePending = await firestore.listAccountDeletionRequestsByStatusBefore(
          DELETION_STATUS.PENDING,
          nowIso,
          5
        );
        for (const req of duePending) {
          const scheduled = parseStrictTimestampMs(req?.data?.scheduledDeletionAt);
          if (scheduled.kind === "VALID" && scheduled.ms <= nowMs) {
            candidates.push(req);
          }
        }
      }

      report.deletionsDue = candidates.length;

      if (!config.dryRun && candidates.length > 0 && budget.canSpendWork(3)) {
        // Process one account carefully per cron invocation to stay well inside 50 subrequests.
        const target = candidates[0];
        budget.spend(target.updateTime ? 1 : 2);
        const claim = await claimDeletionRequestForProcessing({
          firestore,
          candidate: target,
          nowMs,
          runId,
        });

        if (claim.claimed) {
          report.deletionsClaimed = 1;
          const uid = claim.doc.id;
          let currentStage = claim.doc.data.currentStage || CLEANUP_STAGES[0];
          let stageCursor = claim.doc.data.stageCursor || null;
          let summary = claim.doc.data.cleanupSummary || {};
          let conflictErrorCode = null;
          if (!CLEANUP_STAGES.includes(currentStage)) {
            currentStage = CLEANUP_STAGES[0];
            stageCursor = null;
          }

          try {
            while (currentStage !== "DONE" && budget.canSpendWork(3)) {
              const step = await executeCleanupStageStep({
                stage: currentStage,
                stageCursor,
                uid,
                firestore,
                authAdmin,
                env,
                budget,
                nowMs,
              });
              summary = mergeCleanupSummary(summary, step.delta);
              if (step.stageAdvanced) {
                currentStage = step.nextStage;
                stageCursor = null;
              } else if (Object.prototype.hasOwnProperty.call(step, "nextCursor")) {
                stageCursor = step.nextCursor;
              }
              if (step.conflictErrorCode) {
                conflictErrorCode = step.conflictErrorCode;
              }
              if (step.hasMoreWork || !step.stageAdvanced) {
                break;
              }
            }

            if (currentStage === "DONE") {
              const completedAtIso = new Date(nowMs).toISOString();
              const version = Number(claim.doc.data.requestVersion) || 1;
              const emailSnapshot = claim.doc.data.emailSnapshot || null;
              let finalEmailSentAt = null;

              if (isValidEmailAddress(emailSnapshot) && !config.emailDryRun && (budget.maxSubrequests - budget.used) >= 5) {
                try {
                  const mail = await enqueueAndAttemptEmail({
                    firestore,
                    env,
                    eventId: outboxEventId("deldone", uid, version),
                    uid,
                    templateKey: EMAIL_TEMPLATES.ACCOUNT_DELETED,
                    toEmail: emailSnapshot,
                    templateData: { completedAt: completedAtIso },
                    nowMs,
                    fetchFn,
                    emailDryRun: config.emailDryRun,
                    attemptSend: true,
                    budget,
                  });
                  if (mail.status === "SENT") {
                    finalEmailSentAt = new Date(nowMs);
                  }
                } catch {
                  // Outbox retry will deliver it safely later.
                }
              }

              budget.spend(1);
              await firestore.patchAccountDeletionRequest(uid, {
                status: DELETION_STATUS.COMPLETED,
                currentStage: "DONE",
                stageCursor: null,
                processingRetryAfter: null,
                cleanupSummary: summary,
                completedAt: new Date(nowMs),
                authDeletedAt: new Date(nowMs),
                processingLeaseOwner: null,
                processingLeaseUntil: null,
                lastErrorCode: null,
                ...(finalEmailSentAt
                  ? { finalEmailSentAt, emailSnapshot: null }
                  : {}),
                updatedAt: new Date(nowMs),
              });
              report.deletionsCompleted = 1;
            } else {
              // Persist checkpoint + cursor and release lease so the next cron run resumes safely.
              budget.spend(1);
              await firestore.patchAccountDeletionRequest(uid, {
                currentStage,
                stageCursor: stageCursor || null,
                cleanupSummary: summary,
                lastErrorCode: conflictErrorCode || null,
                processingRetryAfter: conflictErrorCode
                  ? new Date(nowMs + CONFLICT_BACKOFF_MS)
                  : null,
                processingLeaseOwner: null,
                processingLeaseUntil: null,
                updatedAt: new Date(nowMs),
              });
              report.deletionsPartial = 1;
            }
          } catch (err) {
            const errorCode =
              (err && typeof err.errorCode === "string" && err.errorCode) || "CLEANUP_STAGE_ERROR";
            report.errors.push({ phase: "PROCESSING", stage: currentStage, errorCode });
            report.deletionsPartial = 1;
            // Persist checkpoint + cursor & release lease cleanly so retries resume without skipping Auth!
            budget.spend(1);
            await firestore.patchAccountDeletionRequest(uid, {
              currentStage,
              stageCursor: stageCursor || null,
              cleanupSummary: summary,
              lastErrorCode: errorCode,
              processingRetryAfter: new Date(nowMs + CONFLICT_BACKOFF_MS),
              processingLeaseOwner: null,
              processingLeaseUntil: null,
              updatedAt: new Date(nowMs),
            });
          }
        }
      }
    } catch (err) {
      report.errors.push({
        phase: "PROCESSING",
        errorCode: err?.errorCode || "PROCESSING_QUERY_FAILED",
      });
    }
  }

  // 3. Retry pending (and newly-unblocked WAITING_FOR_CONFIGURATION) email outbox items.
  if (!config.emailDryRun && budget.canSpendWork(4)) {
    try {
      const dueItems = [];
      budget.spend(1);
      const pendingItems = await firestore.listRetryableEmailOutbox(nowIso, 3, "PENDING");
      dueItems.push(...pendingItems);

      if (dueItems.length < 3 && emailCfg.configured && budget.canSpendWork(4)) {
        budget.spend(1);
        const waitingItems = await firestore.listRetryableEmailOutbox(
          nowIso,
          3 - dueItems.length,
          "WAITING_FOR_CONFIGURATION"
        );
        dueItems.push(...waitingItems);
      }

      for (const item of dueItems) {
        if (!item || !item.data || !budget.canSpendWork(2)) break;
        report.outboxRetried += 1;
        const previousAttempts = Number(item.data.attempts) || 0;
        budget.spend(1);
        const sendResult = await sendLifecycleEmail({
          env,
          toEmail: item.data.toEmail,
          templateKey: item.data.templateKey,
          data: item.data.templateData || {},
          idempotencyKey: item.id,
          fetchFn,
        });
        budget.spend(1);
        if (sendResult.outcome === "SENT") {
          report.outboxSent += 1;
          await firestore.patchEmailOutbox(item.id, {
            status: "SENT",
            attempts: previousAttempts + 1,
            lastErrorCode: null,
            providerMessageId: sendResult.providerMessageId || null,
            sentAt: new Date(nowMs),
            updatedAt: new Date(nowMs),
            toEmail: null,
          });
          // Clear emailSnapshot from completed deletion request once final email succeeds.
          if (item.data.templateKey === EMAIL_TEMPLATES.ACCOUNT_DELETED && item.data.uid) {
            if (budget.canSpendWork(1)) {
              budget.spend(1);
              await firestore.patchAccountDeletionRequest(item.data.uid, {
                finalEmailSentAt: new Date(nowMs),
                emailSnapshot: null,
                updatedAt: new Date(nowMs),
              });
            }
          }
        } else if (sendResult.outcome === "NOT_CONFIGURED") {
          // W-1: Keep recoverable indefinitely without incrementing delivery attempts.
          await firestore.patchEmailOutbox(item.id, {
            status: "WAITING_FOR_CONFIGURATION",
            attempts: previousAttempts,
            lastErrorCode: sendResult.errorCode || "EMAIL_PROVIDER_NOT_CONFIGURED",
            updatedAt: new Date(nowMs),
            nextAttemptAt: new Date(nowMs + EMAIL_WAIT_CONFIG_BACKOFF_MS),
          });
        } else {
          const attempts = previousAttempts + 1;
          const terminal = !sendResult.retryable || attempts >= MAX_EMAIL_ATTEMPTS;
          await firestore.patchEmailOutbox(item.id, {
            status: terminal ? "FAILED" : "PENDING",
            attempts,
            lastErrorCode: sendResult.errorCode || "EMAIL_SEND_FAILED",
            updatedAt: new Date(nowMs),
            nextAttemptAt: terminal
              ? new Date(nowMs)
              : new Date(nextEmailAttemptIso(nowMs, attempts)),
          });
        }
      }
    } catch (err) {
      report.errors.push({
        phase: "EMAIL_OUTBOX",
        errorCode: err?.errorCode || "OUTBOX_QUERY_FAILED",
      });
    }
  }

  report.subrequestsUsed = budget.used;
  report.status = report.errors.length > 0 ? "PARTIAL_RETRYABLE" : "COMPLETED";
  return report;
}
