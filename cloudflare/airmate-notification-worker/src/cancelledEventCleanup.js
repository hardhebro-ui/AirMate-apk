/**
 * Scheduled automatic cleanup of CANCELLED AirMate events after a configurable retention period.
 *
 * Designed specifically for Firebase Spark (free) + Cloudflare Workers Free:
 *   - Runs via a low-frequency daily Cloudflare Cron Trigger (no paid queues/DBs/Cloud Functions).
 *   - Enforces a strict subrequest budget (default 40 <= 50 Workers Free hard limit, reserving
 *     headroom for OAuth refresh and lock/state release).
 *   - Uses durable cursor pagination + lease locking inside a single server-only Firestore doc:
 *       maintenanceState/cancelledEventCleanup
 *   - Deletes ONLY child data belonging to verified CANCELLED events past retention, then rechecks
 *     the parent event's current status and cancelledAt before deleting events/{eventId}.
 *   - NEVER deletes reports, users, publicProfiles, posts, activities, conversations, messages,
 *     meetings, friendships, or unrelated events/notifications.
 *   - NEVER guesses cancelledAt from updatedAt/createdAt; missing/invalid timestamps are skipped
 *     and counted for operator investigation.
 *   - Supports full dry-run mode (zero DELETE/commit writes).
 */

export const DEFAULT_RETENTION_DAYS = 30;
export const MIN_RETENTION_DAYS = 1;
export const MAX_RETENTION_DAYS = 3650;

export const MAINTENANCE_STATE_ID = "cancelledEventCleanup";
export const LOCK_LEASE_MS = 10 * 60 * 1000; // 10 min lease expires safely after any crash

export const MAX_SUBREQUESTS_PER_RUN = 40; // Safety margin below Workers Free 50-subrequest cap
export const RESERVED_FINALIZE_SUBREQUESTS = 2; // Reserve for lock release / state persistence

export const DEFAULT_EVENT_PAGE_SIZE = 5;
export const DEFAULT_CHILD_BATCH_SIZE = 20;
export const DEFAULT_ANOMALY_SCAN_LIMIT = 10;

const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
const DAY_MS = 24 * 60 * 60 * 1000;

export class CleanupConfigError extends Error {
  constructor(message) {
    super(message);
    this.name = "CleanupConfigError";
  }
}

export function resolveRetentionDays(rawValue) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === "") {
    return DEFAULT_RETENTION_DAYS;
  }
  const str = String(rawValue).trim();
  if (!/^\d+$/.test(str)) {
    throw new CleanupConfigError(
      `Invalid CANCELLED_EVENT_RETENTION_DAYS value "${str}"; expected integer ${MIN_RETENTION_DAYS}-${MAX_RETENTION_DAYS}.`
    );
  }
  const parsed = Number.parseInt(str, 10);
  if (!Number.isSafeInteger(parsed) || parsed < MIN_RETENTION_DAYS || parsed > MAX_RETENTION_DAYS) {
    throw new CleanupConfigError(
      `CANCELLED_EVENT_RETENTION_DAYS must be between ${MIN_RETENTION_DAYS} and ${MAX_RETENTION_DAYS}.`
    );
  }
  return parsed;
}

export function parseBooleanFlag(rawValue, defaultValue = false) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === "") {
    return defaultValue;
  }
  const normalized = String(rawValue).trim().toLowerCase();
  if (normalized === "true" || normalized === "1" || normalized === "yes") return true;
  if (normalized === "false" || normalized === "0" || normalized === "no") return false;
  return defaultValue;
}

/**
 * Strictly parses a Firestore timestamp value (ISO-8601 string or Date).
 * Returns epoch ms or null if missing/invalid. Never falls back to updatedAt/createdAt.
 */
export function parseStrictTimestampMs(value) {
  if (value === null || value === undefined) return { kind: "MISSING", ms: null };
  if (value instanceof Date) {
    const ms = value.getTime();
    return Number.isFinite(ms) && ms > 0 ? { kind: "VALID", ms } : { kind: "INVALID", ms: null };
  }
  if (typeof value !== "string") {
    return { kind: "INVALID", ms: null };
  }
  const trimmed = value.trim();
  if (!trimmed) return { kind: "MISSING", ms: null };
  // Require strict ISO-8601 UTC date-time format (as returned by Firestore REST timestampValue).
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?(?:Z|[+-]\d{2}:\d{2})$/.test(trimmed)) {
    return { kind: "INVALID", ms: null };
  }
  const ms = Date.parse(trimmed);
  if (!Number.isFinite(ms) || ms <= 0) {
    return { kind: "INVALID", ms: null };
  }
  return { kind: "VALID", ms };
}

/**
 * Evaluates whether a single event document is eligible for automatic retention deletion.
 * Returns { eligible: boolean, reason: string, cancelledAtMs?: number }.
 */
export function evaluateEventEligibility(eventData, cutoffMs, nowMs) {
  if (!eventData || typeof eventData !== "object") {
    return { eligible: false, reason: "MISSING_DATA" };
  }
  const status = typeof eventData.status === "string" ? eventData.status.trim().toUpperCase() : "ACTIVE";
  if (status !== "CANCELLED") {
    return { eligible: false, reason: status === "COMPLETED" ? "STATUS_COMPLETED" : "STATUS_NOT_CANCELLED" };
  }

  const ts = parseStrictTimestampMs(eventData.cancelledAt);
  if (ts.kind === "MISSING") {
    return { eligible: false, reason: "MISSING_CANCELLED_AT" };
  }
  if (ts.kind === "INVALID") {
    return { eligible: false, reason: "INVALID_CANCELLED_AT" };
  }
  // Guard against clock skew / future-dated cancelledAt tampering.
  if (ts.ms > nowMs) {
    return { eligible: false, reason: "FUTURE_CANCELLED_AT" };
  }
  if (ts.ms > cutoffMs) {
    return { eligible: false, reason: "WITHIN_RETENTION" };
  }

  return { eligible: true, reason: "ELIGIBLE", cancelledAtMs: ts.ms };
}

export class SubrequestBudget {
  constructor(maxSubrequests = MAX_SUBREQUESTS_PER_RUN, reservedFinalize = RESERVED_FINALIZE_SUBREQUESTS) {
    this.maxSubrequests = Math.max(4, maxSubrequests);
    this.reservedFinalize = Math.max(0, reservedFinalize);
    this.used = 0;
  }

  remainingForWork() {
    return Math.max(0, this.maxSubrequests - this.reservedFinalize - this.used);
  }

  canSpendWork(count = 1) {
    return this.remainingForWork() >= count;
  }

  spend(count = 1) {
    this.used += count;
  }
}

function makeRunId(nowMs) {
  const rand = Math.random().toString(36).slice(2, 10);
  return `run_${nowMs}_${rand}`;
}

function createEmptyReport({ dryRun, retentionDays, cutoffIso }) {
  return {
    ok: true,
    status: "COMPLETED",
    dryRun,
    retentionDays,
    cutoffIso,
    hasMore: false,
    subrequestsUsed: 0,
    batchesExecuted: 0,
    estimatedBatchesRequired: 0,
    eventsEvaluated: 0,
    eventsEligible: 0,
    eventsDeleted: 0,
    eventsDeferred: 0,
    skipped: {
      missingCancelledAt: 0,
      invalidCancelledAt: 0,
      futureCancelledAt: 0,
      withinRetention: 0,
      statusChangedOrRestored: 0,
    },
    deletedChildren: {
      attendees: 0,
      comments: 0,
      eventMemories: 0,
      eventInvitations: 0,
      notifications: 0,
      eventBanners: 0,
    },
    identifiedChildren: {
      attendees: 0,
      comments: 0,
      eventMemories: 0,
      eventInvitations: 0,
      notifications: 0,
      eventBanners: 0,
    },
    preservedSafetyReportsNote:
      "Safety reports in reports/{id} are never modified or deleted; targetType/targetId references remain intact for moderation audit.",
    anomalies: [],
    errors: [],
  };
}

function isAllowedChildPathForEvent(eventId, path) {
  if (typeof path !== "string") return false;
  if (!SAFE_ID_REGEX.test(eventId)) return false;
  const parts = path.split("/");
  if (parts.length === 4 && parts[0] === "events" && parts[1] === eventId) {
    return (
      (parts[2] === "attendees" || parts[2] === "comments") &&
      SAFE_ID_REGEX.test(parts[3])
    );
  }
  if (parts.length === 2) {
    return (
      (parts[0] === "eventMemories" ||
        parts[0] === "eventInvitations" ||
        parts[0] === "notifications") &&
      SAFE_ID_REGEX.test(parts[1])
    );
  }
  return false;
}

function recordSkip(report, reason, eventId) {
  switch (reason) {
    case "MISSING_CANCELLED_AT":
      report.skipped.missingCancelledAt += 1;
      report.anomalies.push({ eventId, reason });
      break;
    case "INVALID_CANCELLED_AT":
      report.skipped.invalidCancelledAt += 1;
      report.anomalies.push({ eventId, reason });
      break;
    case "FUTURE_CANCELLED_AT":
      report.skipped.futureCancelledAt += 1;
      report.anomalies.push({ eventId, reason });
      break;
    case "WITHIN_RETENTION":
      report.skipped.withinRetention += 1;
      break;
    default:
      report.skipped.statusChangedOrRestored += 1;
      break;
  }
}

/**
 * Safely acquires the single durable maintenance lease doc.
 * Returns { acquired: true, state, updateTime } or { acquired: false }.
 */
async function acquireLease({ firestore, nowMs, runId, budget }) {
  budget.spend(1);
  const existing = await firestore.getMaintenanceState(MAINTENANCE_STATE_ID);
  const leaseUntilIso = new Date(nowMs + LOCK_LEASE_MS).toISOString();

  if (!existing) {
    const initialState = {
      lockedUntil: leaseUntilIso,
      ownerRunId: runId,
      cursorEventId: null,
      cursorCancelledAt: null,
      inProgressEventId: null,
      bannerDeletedForEventId: null,
      lastRunStartedAt: new Date(nowMs).toISOString(),
    };
    budget.spend(1);
    const created = await firestore.createMaintenanceStateAtomic(MAINTENANCE_STATE_ID, initialState);
    if (!created || !created.created) {
      return { acquired: false };
    }
    return { acquired: true, state: initialState, updateTime: created.updateTime || null };
  }

  const data = existing.data || {};
  const lockedUntil = parseStrictTimestampMs(data.lockedUntil);
  if (lockedUntil.kind === "VALID" && lockedUntil.ms > nowMs) {
    return { acquired: false };
  }

  const updatedFields = {
    lockedUntil: leaseUntilIso,
    ownerRunId: runId,
    lastRunStartedAt: new Date(nowMs).toISOString(),
  };
  budget.spend(1);
  const patched = await firestore.patchMaintenanceState(
    MAINTENANCE_STATE_ID,
    updatedFields,
    existing.updateTime || null
  );
  if (!patched || patched.conflict) {
    return { acquired: false };
  }

  return {
    acquired: true,
    state: { ...data, ...updatedFields },
    updateTime: null,
  };
}

async function persistStateAndReleaseLease({ firestore, stateUpdate, nowMs, budget }) {
  const payload = {
    ...stateUpdate,
    lockedUntil: null,
    ownerRunId: null,
    lastRunCompletedAt: new Date(nowMs).toISOString(),
  };
  budget.spend(1);
  await firestore.patchMaintenanceState(MAINTENANCE_STATE_ID, payload, null);
}

/**
 * Inspects & cleans (or counts in dry-run) one eligible cancelled event within budget.
 * Returns { completed: boolean, deletedParent: boolean, hasMoreChildren: boolean, bannerDeleted: boolean }.
 */
async function processSingleCancelledEvent({
  firestore,
  eventDoc,
  cutoffMs,
  nowMs,
  dryRun,
  childBatchSize,
  bannerAlreadyDeleted,
  budget,
  report,
}) {
  const eventId = eventDoc.id;
  let bannerDeleted = bannerAlreadyDeleted;

  // Need at least 5 reads for child collections (dry-run or live) + 1 commit in live mode
  const minRequiredForBatch = dryRun ? 5 : 6;
  if (!budget.canSpendWork(minRequiredForBatch)) {
    report.hasMore = true;
    report.eventsDeferred += 1;
    return { completed: false, deletedParent: false, hasMoreChildren: true, bannerDeleted };
  }

  // Fetch bounded slices sequentially to stay gentle on CPU/subrequests.
  budget.spend(1);
  const attendees = await firestore.listEventAttendeesPage(eventId, childBatchSize);
  budget.spend(1);
  const comments = await firestore.listEventCommentsPage(eventId, childBatchSize);
  budget.spend(1);
  const memories = await firestore.listEventMemoriesByEventId(eventId, childBatchSize);
  budget.spend(1);
  const invitations = await firestore.listEventInvitationsByEventId(eventId, childBatchSize);
  budget.spend(1);
  const notifications = await firestore.listEventNotificationsByEventId(eventId, childBatchSize);

  const attendeePaths = attendees
    .map((d) => d.path || `events/${eventId}/attendees/${d.id}`)
    .filter((p) => isAllowedChildPathForEvent(eventId, p));
  const commentPaths = comments
    .map((d) => d.path || `events/${eventId}/comments/${d.id}`)
    .filter((p) => isAllowedChildPathForEvent(eventId, p));
  const memoryPaths = memories
    .filter((d) => d && d.data && d.data.eventId === eventId)
    .map((d) => d.path || `eventMemories/${d.id}`)
    .filter((p) => isAllowedChildPathForEvent(eventId, p));
  const invitationPaths = invitations
    .filter((d) => d && d.data && d.data.eventId === eventId)
    .map((d) => d.path || `eventInvitations/${d.id}`)
    .filter((p) => isAllowedChildPathForEvent(eventId, p));
  const notificationPaths = notifications
    .filter(
      (d) =>
        d &&
        d.data &&
        d.data.targetType === "EVENT" &&
        d.data.targetId === eventId
    )
    .map((d) => d.path || `notifications/${d.id}`)
    .filter((p) => isAllowedChildPathForEvent(eventId, p));

  const batchPaths = [
    ...attendeePaths,
    ...commentPaths,
    ...memoryPaths,
    ...invitationPaths,
    ...notificationPaths,
  ];

  report.identifiedChildren.attendees += attendeePaths.length;
  report.identifiedChildren.comments += commentPaths.length;
  report.identifiedChildren.eventMemories += memoryPaths.length;
  report.identifiedChildren.eventInvitations += invitationPaths.length;
  report.identifiedChildren.notifications += notificationPaths.length;

  const hasBannerHint = Boolean(eventDoc.data && eventDoc.data.hasBanner === true);
  if (hasBannerHint && !bannerDeleted) {
    report.identifiedChildren.eventBanners += 1;
  }

  const moreChildrenRemain =
    attendees.length >= childBatchSize ||
    comments.length >= childBatchSize ||
    memories.length >= childBatchSize ||
    invitations.length >= childBatchSize ||
    notifications.length >= childBatchSize;

  if (batchPaths.length > 0) {
    report.estimatedBatchesRequired += 1;
  }

  if (dryRun) {
    // Dry-run never writes, commits, or deletes anything.
    if (moreChildrenRemain) {
      report.hasMore = true;
    }
    return {
      completed: !moreChildrenRemain,
      deletedParent: false,
      hasMoreChildren: moreChildrenRemain,
      bannerDeleted: bannerAlreadyDeleted,
    };
  }

  // Live delete phase 1: Delete bounded batch of child documents in a single atomic :commit call.
  if (batchPaths.length > 0) {
    budget.spend(1);
    await firestore.commitEventCleanupDeletes(batchPaths);
    report.batchesExecuted += 1;
    report.deletedChildren.attendees += attendeePaths.length;
    report.deletedChildren.comments += commentPaths.length;
    report.deletedChildren.eventMemories += memoryPaths.length;
    report.deletedChildren.eventInvitations += invitationPaths.length;
    report.deletedChildren.notifications += notificationPaths.length;
  }

  // If any child collection returned a full page, DO NOT delete the parent event yet.
  if (moreChildrenRemain) {
    report.hasMore = true;
    return { completed: false, deletedParent: false, hasMoreChildren: true, bannerDeleted };
  }

  // Live delete phase 2: Delete event banner (idempotent; 404 means already absent).
  if (!bannerDeleted) {
    if (!budget.canSpendWork(1)) {
      report.hasMore = true;
      return { completed: false, deletedParent: false, hasMoreChildren: false, bannerDeleted: false };
    }
    budget.spend(1);
    const removedBanner = await firestore.deleteEventBanner(eventId);
    bannerDeleted = true;
    if (removedBanner) {
      report.deletedChildren.eventBanners += 1;
    }
  }

  // Live delete phase 3: Final mandatory recheck of parent event status & cancelledAt
  // before deleting the parent document (protects against restore-to-ACTIVE races).
  if (!budget.canSpendWork(2)) {
    report.hasMore = true;
    return { completed: false, deletedParent: false, hasMoreChildren: false, bannerDeleted };
  }
  budget.spend(1);
  const latest = await firestore.getEvent(eventId);
  if (!latest) {
    // Already deleted concurrently -> idempotent completion.
    return { completed: true, deletedParent: false, hasMoreChildren: false, bannerDeleted: true };
  }
  const recheck = evaluateEventEligibility(latest.data, cutoffMs, nowMs);
  if (!recheck.eligible) {
    recordSkip(report, recheck.reason, eventId);
    return { completed: true, deletedParent: false, hasMoreChildren: false, bannerDeleted: true };
  }

  // Live delete phase 4: Delete parent event document strictly last.
  budget.spend(1);
  const deleted = await firestore.deleteEventDoc(eventId);
  if (deleted) {
    report.eventsDeleted += 1;
  }
  return { completed: true, deletedParent: deleted, hasMoreChildren: false, bannerDeleted: true };
}

/**
 * Main entry point invoked by Cloudflare Workers `scheduled()` and local tests/dry-runs.
 * Never exposed as an unauthenticated HTTP route.
 */
export async function runCancelledEventCleanup({
  firestore,
  env = {},
  nowMs = Date.now(),
  dryRun = null,
  retentionDays = null,
  eventPageSize = DEFAULT_EVENT_PAGE_SIZE,
  childBatchSize = DEFAULT_CHILD_BATCH_SIZE,
  maxSubrequests = MAX_SUBREQUESTS_PER_RUN,
  initialSubrequestsUsed = 0,
  scanAnomalies = true,
}) {
  const effectiveRetentionDays =
    retentionDays !== null
      ? resolveRetentionDays(retentionDays)
      : resolveRetentionDays(env.CANCELLED_EVENT_RETENTION_DAYS);

  const effectiveDryRun =
    dryRun !== null
      ? Boolean(dryRun)
      : parseBooleanFlag(env.CLEANUP_DRY_RUN, true);

  const cutoffMs = nowMs - effectiveRetentionDays * DAY_MS;
  const cutoffIso = new Date(cutoffMs).toISOString();
  const report = createEmptyReport({
    dryRun: effectiveDryRun,
    retentionDays: effectiveRetentionDays,
    cutoffIso,
  });

  const budget = new SubrequestBudget(maxSubrequests, effectiveDryRun ? 0 : RESERVED_FINALIZE_SUBREQUESTS);
  budget.used = Math.max(0, Number(initialSubrequestsUsed) || 0);

  const safeEventPageSize = Math.min(Math.max(1, Number(eventPageSize) || DEFAULT_EVENT_PAGE_SIZE), 10);
  const safeChildBatchSize = Math.min(Math.max(1, Number(childBatchSize) || DEFAULT_CHILD_BATCH_SIZE), 30);

  const runId = makeRunId(nowMs);
  let state = {
    cursorEventId: null,
    cursorCancelledAt: null,
    inProgressEventId: null,
    bannerDeletedForEventId: null,
  };
  let leaseAcquired = false;

  try {
    if (!effectiveDryRun) {
      const lease = await acquireLease({ firestore, nowMs, runId, budget });
      if (!lease.acquired) {
        report.status = "SKIPPED_LOCKED";
        report.subrequestsUsed = budget.used;
        return report;
      }
      leaseAcquired = true;
      state = {
        cursorEventId: lease.state.cursorEventId || null,
        cursorCancelledAt: lease.state.cursorCancelledAt || null,
        inProgressEventId: lease.state.inProgressEventId || null,
        bannerDeletedForEventId: lease.state.bannerDeletedForEventId || null,
      };
    }

    const candidates = [];

    // Step 1: Resume any partially cleaned event first so we never abandon it.
    if (state.inProgressEventId && budget.canSpendWork(1)) {
      budget.spend(1);
      const resumed = await firestore.getEvent(state.inProgressEventId);
      if (resumed) {
        candidates.push({ ...resumed, _resumed: true });
      } else {
        state.inProgressEventId = null;
        state.bannerDeletedForEventId = null;
      }
    }

    // Step 2: Query next page of eligible cancelled events using indexed cursor pagination.
    if (!state.inProgressEventId && budget.canSpendWork(1)) {
      const cursor =
        state.cursorEventId && state.cursorCancelledAt
          ? { id: state.cursorEventId, cancelledAt: state.cursorCancelledAt }
          : null;
      budget.spend(1);
      const page = await firestore.listCancelledEventsBeforeCutoff(
        cutoffIso,
        safeEventPageSize,
        cursor
      );
      if (page.length >= safeEventPageSize) {
        report.hasMore = true;
      }
      for (const doc of page) {
        candidates.push({ ...doc, _resumed: false });
      }

      // Advance cursor only once page completes (if budget cuts off early, update per-event).
      if (page.length === 0 && cursor !== null) {
        // Wrap cursor back to beginning for next daily cycle.
        state.cursorEventId = null;
        state.cursorCancelledAt = null;
      }
    }

    // Step 3: Process candidates sequentially within subrequest budget.
    for (const eventDoc of candidates) {
      if (!eventDoc || !SAFE_ID_REGEX.test(eventDoc.id)) continue;
      report.eventsEvaluated += 1;

      const check = evaluateEventEligibility(eventDoc.data, cutoffMs, nowMs);
      if (!check.eligible) {
        recordSkip(report, check.reason, eventDoc.id);
        if (eventDoc._resumed) {
          state.inProgressEventId = null;
          state.bannerDeletedForEventId = null;
        } else if (check.reason !== "MISSING_CANCELLED_AT" && check.reason !== "INVALID_CANCELLED_AT" && eventDoc.data && eventDoc.data.cancelledAt) {
          state.cursorEventId = eventDoc.id;
          state.cursorCancelledAt = eventDoc.data.cancelledAt;
        }
        continue;
      }

      report.eventsEligible += 1;
      const bannerAlreadyDeleted = state.bannerDeletedForEventId === eventDoc.id;

      try {
        const res = await processSingleCancelledEvent({
          firestore,
          eventDoc,
          cutoffMs,
          nowMs,
          dryRun: effectiveDryRun,
          childBatchSize: safeChildBatchSize,
          bannerAlreadyDeleted,
          budget,
          report,
        });

        if (res.completed) {
          if (eventDoc._resumed) {
            state.inProgressEventId = null;
            state.bannerDeletedForEventId = null;
          } else {
            state.cursorEventId = eventDoc.id;
            state.cursorCancelledAt = eventDoc.data.cancelledAt;
          }
        } else {
          // Retain durable resume pointer so next invocation finishes this event cleanly.
          state.inProgressEventId = eventDoc.id;
          state.bannerDeletedForEventId = res.bannerDeleted ? eventDoc.id : null;
          report.hasMore = true;
          break;
        }
      } catch (err) {
        // Temporary failure must NEVER abandon this event or delete its parent prematurely.
        report.errors.push({
          eventId: eventDoc.id,
          errorCode: (err && typeof err.errorCode === "string" && err.errorCode) || "CLEANUP_STEP_FAILED",
        });
        state.inProgressEventId = eventDoc.id;
        report.hasMore = true;
        report.status = "PARTIAL_RETRYABLE";
        break;
      }
    }

    // Step 4: Optional bounded diagnostic scan for CANCELLED events missing/invalid cancelledAt.
    // Runs only when no backlog work consumed the budget (or always in dry-run if budget allows).
    const shouldScanAnomalies =
      scanAnomalies &&
      !state.inProgressEventId &&
      typeof firestore.listCancelledEventsPage === "function" &&
      budget.canSpendWork(1) &&
      (effectiveDryRun || candidates.length === 0);

    if (shouldScanAnomalies) {
      budget.spend(1);
      const sampleCancelled = await firestore.listCancelledEventsPage(DEFAULT_ANOMALY_SCAN_LIMIT);
      const seenAnomalyIds = new Set(report.anomalies.map((a) => a.eventId));
      for (const doc of sampleCancelled) {
        if (!doc || seenAnomalyIds.has(doc.id)) continue;
        const check = evaluateEventEligibility(doc.data, cutoffMs, nowMs);
        if (
          check.reason === "MISSING_CANCELLED_AT" ||
          check.reason === "INVALID_CANCELLED_AT" ||
          check.reason === "FUTURE_CANCELLED_AT"
        ) {
          recordSkip(report, check.reason, doc.id);
          seenAnomalyIds.add(doc.id);
        } else if (effectiveDryRun && check.reason === "WITHIN_RETENTION") {
          report.skipped.withinRetention += 1;
        }
      }
    }

    // Reset cursor when a full pass finishes cleanly so the next daily run starts fresh.
    if (!effectiveDryRun && !report.hasMore && !state.inProgressEventId) {
      state.cursorEventId = null;
      state.cursorCancelledAt = null;
    }
  } finally {
    if (leaseAcquired) {
      try {
        await persistStateAndReleaseLease({
          firestore,
          stateUpdate: {
            cursorEventId: state.cursorEventId,
            cursorCancelledAt: state.cursorCancelledAt,
            inProgressEventId: state.inProgressEventId,
            bannerDeletedForEventId: state.bannerDeletedForEventId,
          },
          nowMs,
          budget,
        });
      } catch (releaseErr) {
        report.errors.push({
          eventId: null,
          errorCode:
            (releaseErr && typeof releaseErr.errorCode === "string" && releaseErr.errorCode) ||
            "LEASE_RELEASE_FAILED",
        });
      }
    }
  }

  report.subrequestsUsed = budget.used;
  return report;
}
