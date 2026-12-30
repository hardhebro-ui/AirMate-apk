"use strict";

const { isSafeId, parseStrictTimestampMs, resolveConfig } = require("./config");

const LEASE_DOC_PATH = "maintenanceState/cancelledEventCleanup";
const LEASE_MS = 10 * 60 * 1000;
const CHILD_PAGE_SIZE = 50;

// Strictly allowlisted child collections for cancelled-event cleanup.
// NEVER touches reports, users, conversations, messages, meetings, or friendships.
const ALLOWED_CHILD_DELETE_TOP_LEVEL = Object.freeze(
  new Set(["eventInvitations", "notifications", "eventMemories", "eventBanners", "events"])
);

function assertSafeCleanupPath(relativePath) {
  const parts = String(relativePath || "").split("/");
  if (parts.length < 2 || !ALLOWED_CHILD_DELETE_TOP_LEVEL.has(parts[0])) {
    throw new Error(`DISALLOWED_CLEANUP_PATH:${relativePath}`);
  }
  return relativePath;
}

function isEligibleCancelledEvent(data, cutoffMs) {
  if (!data || typeof data !== "object") return { eligible: false, reason: "MISSING_DATA" };
  const status = String(data.status || "").trim().toUpperCase();
  if (status !== "CANCELLED") return { eligible: false, reason: "NOT_CANCELLED" };
  const cancelledAt = parseStrictTimestampMs(data.cancelledAt);
  if (cancelledAt.kind !== "VALID") {
    return { eligible: false, reason: "MISSING_OR_INVALID_CANCELLED_AT" };
  }
  if (cancelledAt.ms > cutoffMs) {
    return { eligible: false, reason: "WITHIN_RETENTION_WINDOW" };
  }
  return { eligible: true, reason: "ELIGIBLE" };
}

async function acquireCleanupLease(db, runId, nowMs) {
  const leaseRef = db.doc(LEASE_DOC_PATH);
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(leaseRef);
    const data = snap && snap.exists ? snap.data() || {} : {};
    const leaseUntil = parseStrictTimestampMs(data.leaseUntil);
    if (leaseUntil.kind === "VALID" && leaseUntil.ms > nowMs) {
      return { acquired: false, cursor: data.cursor || null };
    }
    tx.set(
      leaseRef,
      {
        leaseOwner: runId,
        leaseUntil: new Date(nowMs + LEASE_MS),
        lastRunStartedAt: new Date(nowMs),
      },
      { merge: true }
    );
    return { acquired: true, cursor: data.cursor || null };
  });
}

async function releaseCleanupLease(db, runId, cursor, nowMs) {
  const leaseRef = db.doc(LEASE_DOC_PATH);
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(leaseRef);
    if (!snap || !snap.exists) return;
    const data = snap.data() || {};
    if (data.leaseOwner && data.leaseOwner !== runId) return;
    tx.set(
      leaseRef,
      {
        leaseOwner: null,
        leaseUntil: null,
        cursor: cursor || null,
        lastRunCompletedAt: new Date(nowMs),
      },
      { merge: true }
    );
  });
}

async function commitCleanupDeletes(db, paths) {
  const safe = paths.map(assertSafeCleanupPath);
  if (safe.length === 0) return 0;
  const batch = db.batch();
  for (const p of safe) batch.delete(db.doc(p));
  await batch.commit();
  return safe.length;
}

/**
 * Scheduled cancelled-event cleanup (`0 3 * * *`).
 * Strictly disabled and dry-run by default. Never deletes reports, users,
 * conversations, messages, meetings, or friendships.
 */
async function runCancelledEventCleanup({
  db,
  env = {},
  nowMs = Date.now(),
  maxEventsPerRun = 10,
  docIdField = null,
}) {
  const config = resolveConfig(env);
  const report = {
    ok: true,
    enabled: config.cancelledEventCleanupEnabled,
    dryRun: config.cleanupDryRun,
    retentionDays: config.cancelledEventRetentionDays,
    scanned: 0,
    eligible: 0,
    skippedInvalidCancelledAt: 0,
    deletedEvents: 0,
    deletedChildDocs: 0,
    errors: [],
  };

  if (!config.cancelledEventCleanupEnabled) {
    return { ...report, status: "DISABLED" };
  }

  const runId = `evclean_${nowMs}_${Math.random().toString(36).slice(2, 8)}`;
  const lease = await acquireCleanupLease(db, runId, nowMs);
  if (!lease.acquired) {
    return { ...report, status: "LEASE_HELD" };
  }

  const cutoffMs = nowMs - config.cancelledEventRetentionDays * 24 * 60 * 60 * 1000;
  const resolvedDocIdField =
    docIdField || require("firebase-admin/firestore").FieldPath.documentId();
  let nextCursor = lease.cursor;

  try {
    let query = db
      .collection("events")
      .where("status", "==", "CANCELLED")
      .where("cancelledAt", "<=", new Date(cutoffMs))
      .orderBy("cancelledAt", "asc")
      .orderBy(resolvedDocIdField, "asc");

    if (nextCursor && isSafeId(nextCursor)) {
      const cursorSnap = await db.collection("events").doc(nextCursor).get();
      if (cursorSnap && cursorSnap.exists) {
        query = query.startAfter(cursorSnap);
      }
    }

    const snap = await query.limit(maxEventsPerRun).get();
    if (snap.docs.length === 0) {
      nextCursor = null;
      return { ...report, status: config.cleanupDryRun ? "DRY_RUN" : "OK" };
    }

    for (const evDoc of snap.docs) {
      report.scanned += 1;
      const evId = evDoc.id;
      if (!isSafeId(evId)) continue;
      const check = isEligibleCancelledEvent(evDoc.data() || {}, cutoffMs);
      if (!check.eligible) {
        if (check.reason === "MISSING_OR_INVALID_CANCELLED_AT") {
          report.skippedInvalidCancelledAt += 1;
        }
        nextCursor = evId;
        continue;
      }

      report.eligible += 1;
      if (config.cleanupDryRun) {
        nextCursor = evId;
        continue;
      }

      // Bounded child-only deletes first.
      const [attSnap, comSnap, memSnap, invSnap, notifSnap] = await Promise.all([
        db.collection("events").doc(evId).collection("attendees").limit(CHILD_PAGE_SIZE).get(),
        db.collection("events").doc(evId).collection("comments").limit(CHILD_PAGE_SIZE).get(),
        db.collection("eventMemories").where("eventId", "==", evId).limit(CHILD_PAGE_SIZE).get(),
        db.collection("eventInvitations").where("eventId", "==", evId).limit(CHILD_PAGE_SIZE).get(),
        db
          .collection("notifications")
          .where("targetType", "==", "EVENT")
          .where("targetId", "==", evId)
          .limit(CHILD_PAGE_SIZE)
          .get(),
      ]);

      const childPaths = [
        ...attSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `events/${evId}/attendees/${d.id}`),
        ...comSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `events/${evId}/comments/${d.id}`),
        ...memSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `eventMemories/${d.id}`),
        ...invSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `eventInvitations/${d.id}`),
        ...notifSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `notifications/${d.id}`),
        `eventBanners/${evId}`,
      ];

      const deletedChildren = await commitCleanupDeletes(db, childPaths);
      report.deletedChildDocs += deletedChildren;

      const hasMoreChildren =
        attSnap.docs.length >= CHILD_PAGE_SIZE ||
        comSnap.docs.length >= CHILD_PAGE_SIZE ||
        memSnap.docs.length >= CHILD_PAGE_SIZE ||
        invSnap.docs.length >= CHILD_PAGE_SIZE ||
        notifSnap.docs.length >= CHILD_PAGE_SIZE;

      if (hasMoreChildren) {
        // Stay on this event on next scheduled run until all child docs are removed.
        break;
      }

      // Mandatory parent recheck immediately before deleting parent event document.
      const recheck = await db.collection("events").doc(evId).get();
      if (recheck && recheck.exists) {
        const recheckEligibility = isEligibleCancelledEvent(recheck.data() || {}, cutoffMs);
        if (!recheckEligibility.eligible) {
          nextCursor = evId;
          continue;
        }
        await commitCleanupDeletes(db, [`events/${evId}`]);
        report.deletedEvents += 1;
      }
      nextCursor = evId;
    }

    if (snap.docs.length < maxEventsPerRun) {
      nextCursor = null;
    }
    return { ...report, status: config.cleanupDryRun ? "DRY_RUN" : "OK" };
  } catch (err) {
    report.ok = false;
    report.errors.push({
      errorCode: String((err && (err.code || err.errorCode)) || "CLEANUP_FAILED"),
    });
    return { ...report, status: "ERROR" };
  } finally {
    await releaseCleanupLease(db, runId, nextCursor, nowMs);
  }
}

module.exports = {
  LEASE_DOC_PATH,
  ALLOWED_CHILD_DELETE_TOP_LEVEL,
  isEligibleCancelledEvent,
  runCancelledEventCleanup,
};
