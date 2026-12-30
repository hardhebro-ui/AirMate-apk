"use strict";

const DEFAULT_PROJECT_ID = "project-life-1066c";
const DEFAULT_REGION = "us-central1";
const DEFAULT_GRACE_DAYS = 7;
const MIN_GRACE_DAYS = 1;
const MAX_GRACE_DAYS = 30;
const DEFAULT_CANCELLED_EVENT_RETENTION_DAYS = 30;
const MIN_RETENTION_DAYS = 7;
const MAX_RETENTION_DAYS = 365;

const DELETION_TASK_QUEUE_NAME = "processAccountDeletionTask";
const MAX_EVENT_FANOUT_PER_REQUEST = 25;
const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

/**
 * Strictly parses a boolean environment flag. Fails safely to `fallback`.
 */
function parseBooleanFlag(rawValue, fallback = false) {
  if (typeof rawValue === "boolean") return rawValue;
  if (rawValue === undefined || rawValue === null) return fallback;
  const normalized = String(rawValue).trim().toLowerCase();
  if (normalized === "true" || normalized === "1") return true;
  if (normalized === "false" || normalized === "0") return false;
  return fallback;
}

/**
 * Parses an integer parameter bounded strictly to [min, max], returning `fallback` otherwise.
 */
function parseBoundedInt(rawValue, fallback, min, max) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === "") {
    return fallback;
  }
  const str = String(rawValue).trim();
  if (!/^\d+$/.test(str)) return fallback;
  const parsed = Number.parseInt(str, 10);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) return fallback;
  return parsed;
}

/**
 * Strictly converts Date, ISO-8601 string, or Firestore Timestamp-like objects into epoch millis.
 * Returns { kind: "VALID", ms } | { kind: "MISSING" } | { kind: "INVALID" }.
 */
function parseStrictTimestampMs(raw) {
  if (raw === undefined || raw === null || raw === "") {
    return { kind: "MISSING", ms: null };
  }
  if (raw instanceof Date) {
    const ms = raw.getTime();
    return Number.isFinite(ms) ? { kind: "VALID", ms } : { kind: "INVALID", ms: null };
  }
  if (typeof raw === "object" && typeof raw.toMillis === "function") {
    const ms = raw.toMillis();
    return Number.isFinite(ms) ? { kind: "VALID", ms } : { kind: "INVALID", ms: null };
  }
  if (typeof raw === "object" && typeof raw.toDate === "function") {
    const d = raw.toDate();
    if (d instanceof Date && Number.isFinite(d.getTime())) {
      return { kind: "VALID", ms: d.getTime() };
    }
    return { kind: "INVALID", ms: null };
  }
  if (typeof raw === "object" && Number.isFinite(raw._seconds)) {
    const ms = raw._seconds * 1000 + Math.floor((Number(raw._nanoseconds) || 0) / 1e6);
    return { kind: "VALID", ms };
  }
  if (typeof raw === "string") {
    const trimmed = raw.trim();
    if (!trimmed) return { kind: "MISSING", ms: null };
    const ms = Date.parse(trimmed);
    return Number.isFinite(ms) ? { kind: "VALID", ms } : { kind: "INVALID", ms: null };
  }
  return { kind: "INVALID", ms: null };
}

function toIsoOrNull(raw) {
  const parsed = parseStrictTimestampMs(raw);
  return parsed.kind === "VALID" ? new Date(parsed.ms).toISOString() : null;
}

function isSafeId(id) {
  return typeof id === "string" && SAFE_ID_REGEX.test(id);
}

/**
 * Resolves runtime configuration from an env object.
 * ALL destructive / deletion / cleanup capabilities default strictly to DISABLED and DRY_RUN.
 * Email sending is intentionally DISABLED in this Google-native migration phase.
 */
function resolveConfig(env = {}) {
  return Object.freeze({
    projectId: String(env.GCLOUD_PROJECT || env.GCP_PROJECT || env.AIRMATE_PROJECT_ID || DEFAULT_PROJECT_ID).trim(),
    region: String(env.AIRMATE_FUNCTIONS_REGION || DEFAULT_REGION).trim() || DEFAULT_REGION,
    // Account deletion grace & processing flags (safely disabled/dry-run by default)
    accountDeletionGraceEnabled: parseBooleanFlag(env.ACCOUNT_DELETION_GRACE_ENABLED, false),
    accountDeletionProcessingEnabled: parseBooleanFlag(env.ACCOUNT_DELETION_PROCESSING_ENABLED, false),
    accountDeletionDryRun: parseBooleanFlag(env.ACCOUNT_DELETION_DRY_RUN, true),
    accountDeletionGraceDays: parseBoundedInt(
      env.ACCOUNT_DELETION_GRACE_DAYS,
      DEFAULT_GRACE_DAYS,
      MIN_GRACE_DAYS,
      MAX_GRACE_DAYS
    ),
    // Email is explicitly disabled for now — no third-party provider, no Gmail API, no SMTP.
    emailEnabled: false,
    emailStatus: "EMAIL_DISABLED",
    // Cancelled-event cleanup flags (safely disabled/dry-run by default)
    cancelledEventCleanupEnabled: parseBooleanFlag(env.CANCELLED_EVENT_CLEANUP_ENABLED, false),
    cleanupDryRun: parseBooleanFlag(env.CLEANUP_DRY_RUN, true),
    cancelledEventRetentionDays: parseBoundedInt(
      env.CANCELLED_EVENT_RETENTION_DAYS,
      DEFAULT_CANCELLED_EVENT_RETENTION_DAYS,
      MIN_RETENTION_DAYS,
      MAX_RETENTION_DAYS
    ),
    maxEventFanoutPerRequest: parseBoundedInt(
      env.MAX_EVENT_FANOUT_PER_REQUEST,
      MAX_EVENT_FANOUT_PER_REQUEST,
      1,
      100
    ),
  });
}

module.exports = {
  DEFAULT_PROJECT_ID,
  DEFAULT_REGION,
  DEFAULT_GRACE_DAYS,
  MIN_GRACE_DAYS,
  MAX_GRACE_DAYS,
  DEFAULT_CANCELLED_EVENT_RETENTION_DAYS,
  DELETION_TASK_QUEUE_NAME,
  MAX_EVENT_FANOUT_PER_REQUEST,
  SAFE_ID_REGEX,
  parseBooleanFlag,
  parseBoundedInt,
  parseStrictTimestampMs,
  toIsoOrNull,
  isSafeId,
  resolveConfig,
};
