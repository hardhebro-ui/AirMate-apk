"use strict";

const {
  DEFAULT_GRACE_DAYS,
  isSafeId,
  parseStrictTimestampMs,
  toIsoOrNull,
  resolveConfig,
} = require("./config");
const {
  CLEANUP_STAGES,
  executeCleanupStageStep,
} = require("./accountDeletionStages");

const DAY_MS = 24 * 60 * 60 * 1000;
const PROCESSING_LEASE_MS = 10 * 60 * 1000;
const CONFLICT_BACKOFF_MS = 5 * 60 * 1000;
const RECENT_AUTH_MAX_AGE_SEC = 900; // 15 minutes
const MAX_STAGE_STEPS_PER_TASK = 12;

const DELETION_STATUS = Object.freeze({
  NONE: "NONE",
  PENDING: "PENDING",
  PROCESSING: "PROCESSING",
  RESTORED: "RESTORED",
  COMPLETED: "COMPLETED",
});

/**
 * Email is explicitly out of scope in this Google-native migration phase.
 * This adapter provides a clean extension seam for a future Google-native email service
 * without writing fake SENT records, retrying outbox jobs, or configuring third-party providers.
 */
const disabledEmailNotifier = Object.freeze({
  async notifyLifecycleEvent() {
    return { status: "EMAIL_DISABLED", sent: false };
  },
});

class AccountDeletionError extends Error {
  constructor(message, status = 400, errorCode = "DELETION_ERROR", retryable = false) {
    super(message);
    this.name = "AccountDeletionError";
    this.status = status;
    this.errorCode = errorCode;
    this.retryable = retryable;
  }
}

function assertSafeUid(uid) {
  if (!isSafeId(uid)) {
    throw new AccountDeletionError("Unauthorized", 401, "INVALID_UID", false);
  }
  return uid;
}

/**
 * Strictly requires a finite numeric `auth_time` within the last 15 minutes.
 * Never falls back to `iat`.
 */
function assertRecentAuth(authTime, nowSec) {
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
      "RECENT_LOGIN_REQUIRED",
      false
    );
  }
}

function makeRunId(nowMs) {
  return `delrun_${nowMs}_${Math.random().toString(36).slice(2, 10)}`;
}

function makeInitialCleanupSummary() {
  return {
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
  };
}

function mergeCleanupSummary(existing = {}, delta = {}) {
  const out = { ...(existing || {}) };
  for (const [k, v] of Object.entries(delta || {})) {
    out[k] = (Number(out[k]) || 0) + (Number(v) || 0);
  }
  return out;
}

function formatPublicStatus(data, nowMs) {
  if (!data) {
    return {
      ok: true,
      status: DELETION_STATUS.NONE,
      serverNow: new Date(nowMs).toISOString(),
      requestedAt: null,
      scheduledDeletionAt: null,
      restoredAt: null,
      completedAt: null,
      remainingSeconds: 0,
      canRestore: false,
      graceDays: DEFAULT_GRACE_DAYS,
      emailStatus: "EMAIL_DISABLED",
    };
  }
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
    requestedAt: toIsoOrNull(data.requestedAt),
    scheduledDeletionAt: toIsoOrNull(data.scheduledDeletionAt),
    restoredAt: toIsoOrNull(data.restoredAt),
    completedAt: toIsoOrNull(data.completedAt),
    remainingSeconds,
    canRestore,
    graceDays: typeof data.graceDays === "number" ? data.graceDays : DEFAULT_GRACE_DAYS,
    emailStatus: "EMAIL_DISABLED",
    ...(data.lastErrorCode && status === DELETION_STATUS.PROCESSING
      ? { processingState: "RETRYING" }
      : {}),
  };
}

/**
 * Authoritatively verifies the account exists in Firebase Auth.
 * Fails closed on IAM or lookup errors (never falls back to client token email).
 */
async function verifyAuthoritativeAuthUser({ auth, authUid }) {
  if (!auth || typeof auth.getUser !== "function") {
    throw new AccountDeletionError(
      "Account identity verification service is not configured.",
      503,
      "AUTH_ADMIN_NOT_CONFIGURED",
      true
    );
  }
  let record;
  try {
    record = await auth.getUser(authUid);
  } catch (err) {
    const rawCode = String((err && (err.code || err.errorCode)) || "AUTH_ADMIN_LOOKUP_FAILED");
    const safeCode = rawCode.replace(/[^A-Za-z0-9_:/-]/g, "_").slice(0, 64);
    const notFound = rawCode === "auth/user-not-found";
    throw new AccountDeletionError(
      notFound
        ? "Account could not be found."
        : "Unable to verify your account identity right now. Please try again shortly.",
      notFound ? 404 : 503,
      safeCode,
      !notFound
    );
  }
  if (!record || record.uid !== authUid) {
    throw new AccountDeletionError(
      "Account identity verification failed.",
      403,
      "AUTH_IDENTITY_MISMATCH",
      false
    );
  }
  return record;
}

async function scheduleDeletionTaskSafely(taskScheduler, payload) {
  if (!taskScheduler || typeof taskScheduler.scheduleDeletion !== "function") {
    return { scheduled: false, reason: "NO_TASK_SCHEDULER" };
  }
  try {
    return await taskScheduler.scheduleDeletion(payload);
  } catch (err) {
    const code = String((err && (err.code || err.errorCode)) || "");
    if (code.includes("already-exists") || code === "functions/task-already-exists") {
      return { scheduled: true, deduplicated: true };
    }
    return { scheduled: false, reason: "TASK_ENQUEUE_FAILED" };
  }
}

/**
 * POST /v1/account/deletion/request
 * Starts a server-authoritative 7-day grace period in a single Firestore transaction.
 * Email sending is intentionally disabled; status honestly reports `EMAIL_DISABLED`.
 */
async function requestAccountDeletion({
  authUid,
  authTime,
  nowMs = Date.now(),
  db,
  auth,
  env = {},
  taskScheduler = null,
  emailNotifier = disabledEmailNotifier,
}) {
  const uid = assertSafeUid(authUid);
  const config = resolveConfig(env);
  if (!config.accountDeletionGraceEnabled) {
    throw new AccountDeletionError(
      "Account deletion requests are temporarily unavailable. Please try again later.",
      503,
      "DELETION_GRACE_DISABLED",
      false
    );
  }

  assertRecentAuth(authTime, Math.floor(nowMs / 1000));
  await verifyAuthoritativeAuthUser({ auth, authUid: uid });

  const reqRef = db.collection("accountDeletionRequests").doc(uid);
  const scheduledDeletionAtMs = nowMs + config.accountDeletionGraceDays * DAY_MS;

  const txResult = await db.runTransaction(async (tx) => {
    const snap = await tx.get(reqRef);
    const existing = snap && snap.exists ? snap.data() || {} : null;
    if (existing) {
      const existingStatus = String(existing.status || "").toUpperCase();
      if (existingStatus === DELETION_STATUS.PROCESSING) {
        throw new AccountDeletionError(
          "Your account deletion is already being finalized and can no longer be modified.",
          409,
          "DELETION_ALREADY_PROCESSING",
          false
        );
      }
      if (existingStatus === DELETION_STATUS.PENDING) {
        return { alreadyPending: true, data: existing };
      }
    }

    const nextVersion = existing && existing.requestVersion ? Number(existing.requestVersion) + 1 : 1;
    const newDoc = {
      uid,
      status: DELETION_STATUS.PENDING,
      requestVersion: nextVersion,
      graceDays: config.accountDeletionGraceDays,
      requestedAt: new Date(nowMs),
      scheduledDeletionAt: new Date(scheduledDeletionAtMs),
      restoredAt: null,
      cancelledAt: null,
      completedAt: null,
      processingStartedAt: null,
      processingLeaseOwner: null,
      processingLeaseUntil: null,
      attemptCount: 0,
      lastErrorCode: null,
      currentStage: CLEANUP_STAGES[0],
      stageCursor: null,
      stepSeq: 0,
      processingRetryAfter: null,
      authDeletedAt: null,
      emailStatus: "EMAIL_DISABLED",
      cleanupSummary: makeInitialCleanupSummary(),
      updatedAt: new Date(nowMs),
    };
    tx.set(reqRef, newDoc);
    return { alreadyPending: false, data: newDoc };
  });

  const targetScheduledMs =
    parseStrictTimestampMs(txResult.data.scheduledDeletionAt).ms || scheduledDeletionAtMs;
  const version = Number(txResult.data.requestVersion) || 1;
  const taskResult = await scheduleDeletionTaskSafely(taskScheduler, {
    uid,
    requestVersion: version,
    scheduledDeletionAtMs: targetScheduledMs,
    taskId: `del_${uid}_v${version}_due_${Math.floor(targetScheduledMs / 1000)}`,
  });

  const emailResult = await emailNotifier.notifyLifecycleEvent({
    event: "DELETION_REQUESTED",
    uid,
    requestVersion: version,
    scheduledDeletionAt: new Date(targetScheduledMs).toISOString(),
  });

  return {
    ...formatPublicStatus(txResult.data, nowMs),
    alreadyPending: txResult.alreadyPending,
    emailStatus: emailResult?.status || "EMAIL_DISABLED",
    taskScheduled: Boolean(taskResult.scheduled),
  };
}

/**
 * GET /v1/account/deletion/status
 */
async function getAccountDeletionStatus({ authUid, nowMs = Date.now(), db }) {
  const uid = assertSafeUid(authUid);
  const snap = await db.collection("accountDeletionRequests").doc(uid).get();
  return formatPublicStatus(snap && snap.exists ? snap.data() : null, nowMs);
}

/**
 * POST /v1/account/deletion/cancel (Restore My Account)
 * Atomic transaction guarantees restoration can never race past PROCESSING or deadline.
 */
async function cancelAccountDeletion({
  authUid,
  nowMs = Date.now(),
  db,
  emailNotifier = disabledEmailNotifier,
}) {
  const uid = assertSafeUid(authUid);
  const reqRef = db.collection("accountDeletionRequests").doc(uid);

  const txResult = await db.runTransaction(async (tx) => {
    const snap = await tx.get(reqRef);
    if (!snap || !snap.exists) {
      throw new AccountDeletionError(
        "No pending account deletion request was found for this account.",
        404,
        "DELETION_REQUEST_NOT_FOUND",
        false
      );
    }
    const existing = snap.data() || {};
    const status = String(existing.status || "").toUpperCase();
    if (status === DELETION_STATUS.RESTORED) {
      return { alreadyRestored: true, data: existing };
    }
    if (status === DELETION_STATUS.COMPLETED) {
      throw new AccountDeletionError(
        "This account has already been permanently deleted.",
        409,
        "DELETION_ALREADY_COMPLETED",
        false
      );
    }
    if (status === DELETION_STATUS.PROCESSING) {
      throw new AccountDeletionError(
        "This account is currently being permanently deleted and can no longer be restored.",
        409,
        "DELETION_ALREADY_PROCESSING",
        false
      );
    }
    const scheduled = parseStrictTimestampMs(existing.scheduledDeletionAt);
    if (scheduled.kind !== "VALID" || nowMs >= scheduled.ms) {
      throw new AccountDeletionError(
        "The 7-day recovery window has expired and this account can no longer be restored.",
        409,
        "DELETION_GRACE_EXPIRED",
        false
      );
    }
    const updated = {
      ...existing,
      status: DELETION_STATUS.RESTORED,
      restoredAt: new Date(nowMs),
      cancelledAt: new Date(nowMs),
      processingLeaseOwner: null,
      processingLeaseUntil: null,
      processingRetryAfter: null,
      lastErrorCode: null,
      emailStatus: "EMAIL_DISABLED",
      updatedAt: new Date(nowMs),
    };
    tx.set(reqRef, updated);
    return { alreadyRestored: false, data: updated };
  });

  const emailResult = await emailNotifier.notifyLifecycleEvent({
    event: "ACCOUNT_RESTORED",
    uid,
    requestVersion: Number(txResult.data.requestVersion) || 1,
    restoredAt: toIsoOrNull(txResult.data.restoredAt),
  });

  return {
    ...formatPublicStatus(txResult.data, nowMs),
    alreadyRestored: txResult.alreadyRestored,
    emailStatus: emailResult?.status || "EMAIL_DISABLED",
  };
}

/**
 * Atomically claims a due PENDING request or an expired-lease PROCESSING request.
 * Prevents concurrent PROCESSING vs RESTORED races and honors processingRetryAfter backoff.
 */
async function claimDeletionRequestForProcessing({ db, uid, expectedVersion = null, nowMs, runId }) {
  const reqRef = db.collection("accountDeletionRequests").doc(uid);
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(reqRef);
    if (!snap || !snap.exists) {
      return { claimed: false, reason: "MISSING" };
    }
    const data = snap.data() || {};
    if (expectedVersion !== null && Number(data.requestVersion || 1) !== Number(expectedVersion)) {
      return { claimed: false, reason: "STALE_VERSION" };
    }

    const status = String(data.status || "").toUpperCase();
    if (status === DELETION_STATUS.RESTORED) return { claimed: false, reason: "RESTORED" };
    if (status === DELETION_STATUS.COMPLETED) return { claimed: false, reason: "COMPLETED" };

    const scheduled = parseStrictTimestampMs(data.scheduledDeletionAt);
    if (scheduled.kind !== "VALID" || nowMs < scheduled.ms) {
      return { claimed: false, reason: "NOT_DUE" };
    }

    if (status === DELETION_STATUS.PROCESSING) {
      const retryAfter = parseStrictTimestampMs(data.processingRetryAfter);
      if (retryAfter.kind === "VALID" && retryAfter.ms > nowMs) {
        return { claimed: false, reason: "RETRY_BACKOFF" };
      }
      const lease = parseStrictTimestampMs(data.processingLeaseUntil);
      if (lease.kind === "VALID" && lease.ms > nowMs) {
        return { claimed: false, reason: "LEASE_ACTIVE" };
      }
    } else if (status !== DELETION_STATUS.PENDING) {
      return { claimed: false, reason: "WRONG_STATUS" };
    }

    const leaseUntilMs = nowMs + PROCESSING_LEASE_MS;
    const nextAttempt = (Number(data.attemptCount) || 0) + 1;
    const updated = {
      ...data,
      status: DELETION_STATUS.PROCESSING,
      processingLeaseOwner: runId,
      processingLeaseUntil: new Date(leaseUntilMs),
      processingStartedAt: data.processingStartedAt
        ? new Date(parseStrictTimestampMs(data.processingStartedAt).ms || nowMs)
        : new Date(nowMs),
      processingRetryAfter: null,
      attemptCount: nextAttempt,
      updatedAt: new Date(nowMs),
    };
    tx.set(reqRef, updated);
    return { claimed: true, data: updated };
  });
}

/**
 * Executes a bounded Cloud Tasks worker step for one account deletion request.
 * Safe against duplicate task delivery, restored accounts, mid-stage crashes, and conflicts.
 */
async function processDeletionTask({
  payload = {},
  db,
  auth,
  env = {},
  nowMs = Date.now(),
  taskScheduler = null,
  maxSteps = MAX_STAGE_STEPS_PER_TASK,
  pageSizes = {},
  deleteFieldValue,
  docIdField,
}) {
  const config = resolveConfig(env);
  if (!config.accountDeletionProcessingEnabled) {
    return { ok: true, status: "PROCESSING_DISABLED" };
  }
  if (config.accountDeletionDryRun) {
    return { ok: true, status: "DRY_RUN_SKIPPED" };
  }

  const uid = assertSafeUid(payload.uid);
  const expectedVersion =
    payload.requestVersion !== undefined && payload.requestVersion !== null
      ? Number(payload.requestVersion)
      : null;
  const runId = makeRunId(nowMs);

  const claim = await claimDeletionRequestForProcessing({
    db,
    uid,
    expectedVersion,
    nowMs,
    runId,
  });
  if (!claim.claimed) {
    return { ok: true, status: "SKIPPED", reason: claim.reason, uid };
  }

  const reqRef = db.collection("accountDeletionRequests").doc(uid);
  let currentStage = CLEANUP_STAGES.includes(claim.data.currentStage)
    ? claim.data.currentStage
    : CLEANUP_STAGES[0];
  let stageCursor = claim.data.stageCursor || null;
  let stepSeq = Number(claim.data.stepSeq) || 0;
  let summary = claim.data.cleanupSummary || makeInitialCleanupSummary();
  let conflictErrorCode = null;
  let failedErrorCode = null;

  try {
    for (let i = 0; i < maxSteps && currentStage !== "DONE"; i += 1) {
      const step = await executeCleanupStageStep({
        stage: currentStage,
        stageCursor,
        uid,
        db,
        auth,
        nowMs,
        pageSizes,
        deleteFieldValue,
        docIdField,
      });
      summary = mergeCleanupSummary(summary, step.delta);
      stepSeq += 1;

      if (step.conflictErrorCode) {
        stageCursor = step.nextCursor || null;
        conflictErrorCode = step.conflictErrorCode;
        break;
      }

      if (step.stageAdvanced) {
        currentStage = step.nextStage;
        stageCursor = null;
      } else {
        stageCursor = step.nextCursor || null;
      }

      // Persist durable checkpoint after every successful step so crashes never lose cursor progress.
      await reqRef.update({
        currentStage,
        stageCursor,
        stepSeq,
        cleanupSummary: summary,
        updatedAt: new Date(nowMs),
      });
    }
  } catch (err) {
    failedErrorCode = String((err && (err.errorCode || err.code)) || "CLEANUP_STEP_FAILED")
      .replace(/[^A-Za-z0-9_:/-]/g, "_")
      .slice(0, 64);
  }

  if (currentStage === "DONE" && !failedErrorCode && !conflictErrorCode) {
    await reqRef.update({
      status: DELETION_STATUS.COMPLETED,
      currentStage: "DONE",
      stageCursor: null,
      stepSeq,
      cleanupSummary: summary,
      authDeletedAt: new Date(nowMs),
      completedAt: new Date(nowMs),
      processingLeaseOwner: null,
      processingLeaseUntil: null,
      processingRetryAfter: null,
      lastErrorCode: null,
      emailStatus: "EMAIL_DISABLED",
      updatedAt: new Date(nowMs),
    });
    return { ok: true, status: "COMPLETED", uid, cleanupSummary: summary };
  }

  const version = Number(claim.data.requestVersion) || 1;
  const retryDelayMs = conflictErrorCode || failedErrorCode ? CONFLICT_BACKOFF_MS : 0;
  const nextRetryAtMs = nowMs + retryDelayMs;
  await reqRef.update({
    currentStage,
    stageCursor,
    stepSeq,
    cleanupSummary: summary,
    processingLeaseOwner: null,
    processingLeaseUntil: null,
    processingRetryAfter: retryDelayMs > 0 ? new Date(nextRetryAtMs) : null,
    lastErrorCode: conflictErrorCode || failedErrorCode || null,
    updatedAt: new Date(nowMs),
  });

  await scheduleDeletionTaskSafely(taskScheduler, {
    uid,
    requestVersion: version,
    scheduledDeletionAtMs: nextRetryAtMs,
    taskId: `del_${uid}_v${version}_s${stepSeq}_${currentStage}`,
  });

  return {
    ok: !failedErrorCode,
    status: failedErrorCode ? "RETRY_SCHEDULED" : "PARTIAL",
    uid,
    currentStage,
    stageCursor,
    conflictErrorCode,
    errorCode: failedErrorCode,
  };
}

/**
 * Bounded Cloud Scheduler safety net (`0 * * * *`).
 * Discovers missed due PENDING requests and expired-lease PROCESSING jobs (honoring
 * processingRetryAfter backoff) and schedules/executes bounded processing without scanning unboundedly.
 */
async function reconcileAccountDeletions({
  db,
  auth,
  env = {},
  nowMs = Date.now(),
  taskScheduler = null,
  maxCandidates = 10,
  executeInline = false,
  pageSizes = {},
  deleteFieldValue,
  docIdField,
}) {
  const config = resolveConfig(env);
  const report = {
    ok: true,
    processingEnabled: config.accountDeletionProcessingEnabled,
    dryRun: config.accountDeletionDryRun,
    emailStatus: "EMAIL_DISABLED",
    candidatesFound: 0,
    tasksScheduled: 0,
    inlineProcessed: 0,
    inlineCompleted: 0,
    errors: [],
  };

  if (!config.accountDeletionProcessingEnabled) {
    return { ...report, status: "DISABLED" };
  }

  const dueCandidates = [];
  const processingSnap = await db
    .collection("accountDeletionRequests")
    .where("status", "==", DELETION_STATUS.PROCESSING)
    .limit(maxCandidates)
    .get();
  for (const doc of processingSnap.docs) {
    const data = doc.data() || {};
    const retryAfter = parseStrictTimestampMs(data.processingRetryAfter);
    if (retryAfter.kind === "VALID" && retryAfter.ms > nowMs) continue;
    const lease = parseStrictTimestampMs(data.processingLeaseUntil);
    if (lease.kind !== "VALID" || lease.ms <= nowMs) {
      dueCandidates.push({ id: doc.id, data });
    }
  }

  if (dueCandidates.length < maxCandidates) {
    const remaining = maxCandidates - dueCandidates.length;
    const pendingSnap = await db
      .collection("accountDeletionRequests")
      .where("status", "==", DELETION_STATUS.PENDING)
      .where("scheduledDeletionAt", "<=", new Date(nowMs))
      .limit(remaining)
      .get();
    for (const doc of pendingSnap.docs) {
      const data = doc.data() || {};
      const scheduled = parseStrictTimestampMs(data.scheduledDeletionAt);
      if (scheduled.kind === "VALID" && scheduled.ms <= nowMs) {
        dueCandidates.push({ id: doc.id, data });
      }
    }
  }

  report.candidatesFound = dueCandidates.length;
  if (config.accountDeletionDryRun) {
    return { ...report, status: "DRY_RUN" };
  }

  for (const candidate of dueCandidates) {
    const uid = candidate.id;
    const version = Number(candidate.data.requestVersion) || 1;
    try {
      if (executeInline) {
        const res = await processDeletionTask({
          payload: { uid, requestVersion: version },
          db,
          auth,
          env,
          nowMs,
          taskScheduler,
          pageSizes,
          deleteFieldValue,
          docIdField,
        });
        report.inlineProcessed += 1;
        if (res.status === "COMPLETED") report.inlineCompleted += 1;
      } else {
        const bucket = Math.floor(nowMs / (60 * 60 * 1000));
        const res = await scheduleDeletionTaskSafely(taskScheduler, {
          uid,
          requestVersion: version,
          scheduledDeletionAtMs: nowMs,
          taskId: `del_${uid}_v${version}_rec_${bucket}`,
        });
        if (res.scheduled) report.tasksScheduled += 1;
      }
    } catch (err) {
      report.errors.push({
        uid,
        errorCode: String((err && (err.errorCode || err.code)) || "RECONCILE_FAILED"),
      });
    }
  }

  return { ...report, status: "OK" };
}

module.exports = {
  DAY_MS,
  PROCESSING_LEASE_MS,
  CONFLICT_BACKOFF_MS,
  RECENT_AUTH_MAX_AGE_SEC,
  MAX_STAGE_STEPS_PER_TASK,
  DELETION_STATUS,
  disabledEmailNotifier,
  AccountDeletionError,
  assertRecentAuth,
  formatPublicStatus,
  requestAccountDeletion,
  getAccountDeletionStatus,
  cancelAccountDeletion,
  claimDeletionRequestForProcessing,
  processDeletionTask,
  reconcileAccountDeletions,
};
