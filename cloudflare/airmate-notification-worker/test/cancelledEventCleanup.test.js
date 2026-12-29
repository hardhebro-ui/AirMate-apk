import test from "node:test";
import assert from "node:assert/strict";

import {
  DEFAULT_RETENTION_DAYS,
  LOCK_LEASE_MS,
  MAINTENANCE_STATE_ID,
  MAX_SUBREQUESTS_PER_RUN,
  CleanupConfigError,
  evaluateEventEligibility,
  parseBooleanFlag,
  parseStrictTimestampMs,
  resolveRetentionDays,
  runCancelledEventCleanup,
} from "../src/cancelledEventCleanup.js";
import { FirestoreRestClient } from "../src/firestoreRest.js";
import { createWorkerHandler } from "../src/index.js";

const DAY_MS = 24 * 60 * 60 * 1000;
const BASE_NOW_MS = Date.parse("2026-12-29T03:00:00.000Z");

function daysAgoIso(days) {
  return new Date(BASE_NOW_MS - days * DAY_MS).toISOString();
}

function daysFromNowIso(days) {
  return new Date(BASE_NOW_MS + days * DAY_MS).toISOString();
}

/**
 * In-memory fake Firestore implementing ONLY the methods used by cancelledEventCleanup.
 * Tracks subrequest/operation counts, enforces deletion order, and supports failure injection.
 */
function createFakeFirestore(seed = {}) {
  const clone = (v) => (v === undefined ? undefined : JSON.parse(JSON.stringify(v)));

  const store = {
    maintenanceState: clone(seed.maintenanceState || {}),
    events: clone(seed.events || {}),
    eventBanners: clone(seed.eventBanners || {}),
    attendees: clone(seed.attendees || {}), // key: eventId -> { userId: data }
    comments: clone(seed.comments || {}), // key: eventId -> { commentId: data }
    eventMemories: clone(seed.eventMemories || {}),
    eventInvitations: clone(seed.eventInvitations || {}),
    notifications: clone(seed.notifications || {}),
    // Protected collections (must NEVER be touched or deleted):
    reports: clone(seed.reports || {}),
    users: clone(seed.users || {}),
    publicProfiles: clone(seed.publicProfiles || {}),
    posts: clone(seed.posts || {}),
    activities: clone(seed.activities || {}),
    conversations: clone(seed.conversations || {}),
    meetings: clone(seed.meetings || {}),
    friendships: clone(seed.friendships || {}),
  };

  const ops = [];
  const options = {
    failNextCommitCount: seed.failNextCommitCount || 0,
    onBeforeGetEventRecheck: seed.onBeforeGetEventRecheck || null,
    parentRecheckSeen: new Set(),
  };

  let getEventCountById = {};
  let versionCounter = 1;

  function sortByCancelledAtThenId(docs) {
    return docs.sort((a, b) => {
      const ta = Date.parse(a.data.cancelledAt);
      const tb = Date.parse(b.data.cancelledAt);
      if (ta !== tb) return ta - tb;
      return a.id.localeCompare(b.id);
    });
  }

  return {
    store,
    ops,
    options,

    async getMaintenanceState(stateId) {
      ops.push({ op: "getMaintenanceState", stateId });
      assert.equal(stateId, MAINTENANCE_STATE_ID);
      const entry = store.maintenanceState[stateId];
      if (!entry) return null;
      return { id: stateId, data: clone(entry.data), updateTime: entry.updateTime };
    },

    async createMaintenanceStateAtomic(stateId, payload) {
      ops.push({ op: "createMaintenanceStateAtomic", stateId });
      assert.equal(stateId, MAINTENANCE_STATE_ID);
      if (store.maintenanceState[stateId]) {
        return { created: false };
      }
      const updateTime = `v${versionCounter++}`;
      store.maintenanceState[stateId] = { data: clone(payload), updateTime };
      return { created: true, updateTime };
    },

    async patchMaintenanceState(stateId, fieldsObj, updateTimePrecondition = null) {
      ops.push({ op: "patchMaintenanceState", stateId, lockedUntil: fieldsObj.lockedUntil });
      assert.equal(stateId, MAINTENANCE_STATE_ID);
      const existing = store.maintenanceState[stateId];
      if (!existing) {
        const updateTime = `v${versionCounter++}`;
        store.maintenanceState[stateId] = { data: clone(fieldsObj), updateTime };
        return { conflict: false, updateTime };
      }
      if (updateTimePrecondition && existing.updateTime !== updateTimePrecondition) {
        return { conflict: true };
      }
      const updateTime = `v${versionCounter++}`;
      store.maintenanceState[stateId] = {
        data: { ...existing.data, ...clone(fieldsObj) },
        updateTime,
      };
      return { conflict: false, updateTime };
    },

    async getEvent(eventId) {
      ops.push({ op: "getEvent", eventId });
      getEventCountById[eventId] = (getEventCountById[eventId] || 0) + 1;
      if (
        options.onBeforeGetEventRecheck &&
        !options.parentRecheckSeen.has(eventId)
      ) {
        options.parentRecheckSeen.add(eventId);
        options.onBeforeGetEventRecheck(eventId, store);
      }
      const data = store.events[eventId];
      if (!data) return null;
      return { id: eventId, path: `events/${eventId}`, data: clone(data) };
    },

    async listCancelledEventsBeforeCutoff(cutoffIso, limit = 5, cursor = null) {
      ops.push({ op: "listCancelledEventsBeforeCutoff", cutoffIso, limit, cursor });
      const cutoffMs = Date.parse(cutoffIso);
      const candidates = [];
      for (const [id, data] of Object.entries(store.events)) {
        if (data.status !== "CANCELLED") continue;
        const parsed = parseStrictTimestampMs(data.cancelledAt);
        if (parsed.kind !== "VALID") continue; // Matches Firestore indexed timestamp query
        if (parsed.ms <= cutoffMs) {
          candidates.push({ id, path: `events/${id}`, data: clone(data) });
        }
      }
      sortByCancelledAtThenId(candidates);

      let filtered = candidates;
      if (cursor && cursor.cancelledAt && cursor.id) {
        const cursorMs = Date.parse(cursor.cancelledAt);
        filtered = candidates.filter((doc) => {
          const docMs = Date.parse(doc.data.cancelledAt);
          if (docMs > cursorMs) return true;
          if (docMs === cursorMs && doc.id > cursor.id) return true;
          return false;
        });
      }
      return filtered.slice(0, limit);
    },

    async listCancelledEventsPage(limit = 10) {
      ops.push({ op: "listCancelledEventsPage", limit });
      const docs = [];
      for (const [id, data] of Object.entries(store.events)) {
        if (data.status === "CANCELLED") {
          docs.push({ id, path: `events/${id}`, data: clone(data) });
        }
      }
      return docs.slice(0, limit);
    },

    async listEventAttendeesPage(eventId, limit = 20) {
      ops.push({ op: "listEventAttendeesPage", eventId, limit });
      const map = store.attendees[eventId] || {};
      return Object.entries(map)
        .sort(([a], [b]) => a.localeCompare(b))
        .slice(0, limit)
        .map(([id, data]) => ({
          id,
          path: `events/${eventId}/attendees/${id}`,
          data: clone(data),
        }));
    },

    async listEventCommentsPage(eventId, limit = 20) {
      ops.push({ op: "listEventCommentsPage", eventId, limit });
      const map = store.comments[eventId] || {};
      return Object.entries(map)
        .sort(([a], [b]) => a.localeCompare(b))
        .slice(0, limit)
        .map(([id, data]) => ({
          id,
          path: `events/${eventId}/comments/${id}`,
          data: clone(data),
        }));
    },

    async listEventMemoriesByEventId(eventId, limit = 20) {
      ops.push({ op: "listEventMemoriesByEventId", eventId, limit });
      return Object.entries(store.eventMemories)
        .filter(([, data]) => data.eventId === eventId)
        .sort(([a], [b]) => a.localeCompare(b))
        .slice(0, limit)
        .map(([id, data]) => ({ id, path: `eventMemories/${id}`, data: clone(data) }));
    },

    async listEventInvitationsByEventId(eventId, limit = 20) {
      ops.push({ op: "listEventInvitationsByEventId", eventId, limit });
      return Object.entries(store.eventInvitations)
        .filter(([, data]) => data.eventId === eventId)
        .sort(([a], [b]) => a.localeCompare(b))
        .slice(0, limit)
        .map(([id, data]) => ({ id, path: `eventInvitations/${id}`, data: clone(data) }));
    },

    async listEventNotificationsByEventId(eventId, limit = 20) {
      ops.push({ op: "listEventNotificationsByEventId", eventId, limit });
      return Object.entries(store.notifications)
        .filter(([, data]) => data.targetType === "EVENT" && data.targetId === eventId)
        .sort(([a], [b]) => a.localeCompare(b))
        .slice(0, limit)
        .map(([id, data]) => ({ id, path: `notifications/${id}`, data: clone(data) }));
    },

    async commitEventCleanupDeletes(relativePaths) {
      ops.push({ op: "commitEventCleanupDeletes", paths: [...relativePaths] });
      if (options.failNextCommitCount > 0) {
        options.failNextCommitCount -= 1;
        const err = new Error("Simulated transient Firestore failure");
        err.errorCode = "UNAVAILABLE";
        throw err;
      }
      for (const path of relativePaths) {
        const parts = path.split("/");
        if (parts.length === 4 && parts[0] === "events" && parts[2] === "attendees") {
          if (store.attendees[parts[1]]) delete store.attendees[parts[1]][parts[3]];
        } else if (parts.length === 4 && parts[0] === "events" && parts[2] === "comments") {
          if (store.comments[parts[1]]) delete store.comments[parts[1]][parts[3]];
        } else if (parts.length === 2 && parts[0] === "eventMemories") {
          delete store.eventMemories[parts[1]];
        } else if (parts.length === 2 && parts[0] === "eventInvitations") {
          delete store.eventInvitations[parts[1]];
        } else if (parts.length === 2 && parts[0] === "notifications") {
          delete store.notifications[parts[1]];
        } else {
          throw new Error(`Unexpected path in fake commit: ${path}`);
        }
      }
      return relativePaths.length;
    },

    async deleteEventBanner(eventId) {
      ops.push({ op: "deleteEventBanner", eventId });
      if (!store.eventBanners[eventId]) return false;
      delete store.eventBanners[eventId];
      return true;
    },

    async deleteEventDoc(eventId) {
      ops.push({ op: "deleteEventDoc", eventId });
      if (!store.events[eventId]) return false;
      delete store.events[eventId];
      return true;
    },
  };
}

// --- Configuration helpers ---

test("resolveRetentionDays defaults to 30 and rejects invalid values", () => {
  assert.equal(resolveRetentionDays(undefined), DEFAULT_RETENTION_DAYS);
  assert.equal(resolveRetentionDays(""), 30);
  assert.equal(resolveRetentionDays("7"), 7);
  assert.equal(resolveRetentionDays(90), 90);
  assert.equal(resolveRetentionDays("3650"), 3650);

  assert.throws(() => resolveRetentionDays("0"), CleanupConfigError);
  assert.throws(() => resolveRetentionDays("-5"), CleanupConfigError);
  assert.throws(() => resolveRetentionDays("30.5"), CleanupConfigError);
  assert.throws(() => resolveRetentionDays("thirty"), CleanupConfigError);
  assert.throws(() => resolveRetentionDays("3651"), CleanupConfigError);
});

test("parseBooleanFlag parses safe boolean env strings", () => {
  assert.equal(parseBooleanFlag("true", false), true);
  assert.equal(parseBooleanFlag("1", false), true);
  assert.equal(parseBooleanFlag("false", true), false);
  assert.equal(parseBooleanFlag("0", true), false);
  assert.equal(parseBooleanFlag(undefined, true), true);
  assert.equal(parseBooleanFlag("invalid", false), false);
});

// --- 18 Required Cancelled Event Cleanup Test Cases ---

test("1. ACTIVE events are never deleted", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_active: { status: "ACTIVE", title: "Coffee Meetup", updatedAt: daysAgoIso(120) },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.ok(firestore.store.events.evt_active);
  assert.equal(
    evaluateEventEligibility(firestore.store.events.evt_active, BASE_NOW_MS - 30 * DAY_MS, BASE_NOW_MS).eligible,
    false
  );
});

test("2. COMPLETED events are never deleted", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_done: {
        status: "COMPLETED",
        title: "Past Hike",
        updatedAt: daysAgoIso(200),
        cancelledAt: daysAgoIso(200),
      },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.ok(firestore.store.events.evt_done);
  assert.deepEqual(
    evaluateEventEligibility(firestore.store.events.evt_done, BASE_NOW_MS - 30 * DAY_MS, BASE_NOW_MS),
    { eligible: false, reason: "STATUS_COMPLETED" }
  );
});

test("3. Recently cancelled events are preserved within retention", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_recent: { status: "CANCELLED", cancelledAt: daysAgoIso(10) },
      evt_boundary: { status: "CANCELLED", cancelledAt: daysAgoIso(29) },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.ok(firestore.store.events.evt_recent);
  assert.ok(firestore.store.events.evt_boundary);
});

test("4. Eligible cancelled events past retention are identified and deleted", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_old: { status: "CANCELLED", cancelledAt: daysAgoIso(31), hasBanner: false },
      evt_recent: { status: "CANCELLED", cancelledAt: daysAgoIso(5), hasBanner: false },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsEligible, 1);
  assert.equal(report.eventsDeleted, 1);
  assert.equal(firestore.store.events.evt_old, undefined);
  assert.ok(firestore.store.events.evt_recent);
});

test("5. Missing cancelledAt is skipped and reported (never inferred from updatedAt)", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_missing_ts: {
        status: "CANCELLED",
        updatedAt: daysAgoIso(90),
        createdAt: daysAgoIso(100),
      },
    },
  });

  const direct = evaluateEventEligibility(
    firestore.store.events.evt_missing_ts,
    BASE_NOW_MS - 30 * DAY_MS,
    BASE_NOW_MS
  );
  assert.deepEqual(direct, { eligible: false, reason: "MISSING_CANCELLED_AT" });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
    scanAnomalies: true,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.equal(report.skipped.missingCancelledAt, 1);
  assert.deepEqual(report.anomalies, [{ eventId: "evt_missing_ts", reason: "MISSING_CANCELLED_AT" }]);
  assert.ok(firestore.store.events.evt_missing_ts);
});

test("6. Invalid and future-dated cancelledAt timestamps are skipped and reported", async () => {
  const cutoffMs = BASE_NOW_MS - 30 * DAY_MS;
  assert.deepEqual(
    evaluateEventEligibility({ status: "CANCELLED", cancelledAt: "not-a-date" }, cutoffMs, BASE_NOW_MS),
    { eligible: false, reason: "INVALID_CANCELLED_AT" }
  );
  assert.deepEqual(
    evaluateEventEligibility({ status: "CANCELLED", cancelledAt: 1234567890 }, cutoffMs, BASE_NOW_MS),
    { eligible: false, reason: "INVALID_CANCELLED_AT" }
  );
  assert.deepEqual(
    evaluateEventEligibility({ status: "CANCELLED", cancelledAt: daysFromNowIso(2) }, cutoffMs, BASE_NOW_MS),
    { eligible: false, reason: "FUTURE_CANCELLED_AT" }
  );

  const firestore = createFakeFirestore({
    events: {
      evt_bad_ts: { status: "CANCELLED", cancelledAt: "2026-99-99" },
      evt_future_ts: { status: "CANCELLED", cancelledAt: daysFromNowIso(3) },
    },
  });
  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
    scanAnomalies: true,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.equal(report.skipped.invalidCancelledAt, 1);
  assert.equal(report.skipped.futureCancelledAt, 1);
  assert.ok(firestore.store.events.evt_bad_ts);
  assert.ok(firestore.store.events.evt_future_ts);
});

test("7. Configurable retention durations control eligibility accurately", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_15d: { status: "CANCELLED", cancelledAt: daysAgoIso(15) },
      evt_45d: { status: "CANCELLED", cancelledAt: daysAgoIso(45) },
    },
  });

  const report60 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: true,
    env: { CANCELLED_EVENT_RETENTION_DAYS: "60" },
  });
  assert.equal(report60.retentionDays, 60);
  assert.equal(report60.eventsEligible, 0);

  const report10 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    env: { CANCELLED_EVENT_RETENTION_DAYS: "10" },
  });
  assert.equal(report10.retentionDays, 10);
  assert.equal(report10.eventsDeleted, 2);
});

test("8. Event child cleanup removes all dependent docs and event banner", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_target: { status: "CANCELLED", cancelledAt: daysAgoIso(40), hasBanner: true },
    },
    eventBanners: {
      evt_target: { eventId: "evt_target", imageBase64: "abc" },
    },
    attendees: {
      evt_target: {
        u1: { userId: "u1", status: "APPROVED" },
        u2: { userId: "u2", status: "PENDING" },
      },
    },
    comments: {
      evt_target: {
        c1: { authorId: "u1", kind: "PRE_START" },
        c2: { authorId: "u2", kind: "MEMORY" },
      },
    },
    eventMemories: {
      mem_1: { eventId: "evt_target", authorId: "u1" },
    },
    eventInvitations: {
      evt_target_u3: { eventId: "evt_target", inviteeId: "u3" },
    },
    notifications: {
      notif_evt: { targetType: "EVENT", targetId: "evt_target", recipientId: "u1" },
      notif_post: { targetType: "POST", targetId: "evt_target", recipientId: "u1" },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 1);
  assert.deepEqual(report.deletedChildren, {
    attendees: 2,
    comments: 2,
    eventMemories: 1,
    eventInvitations: 1,
    notifications: 1,
    eventBanners: 1,
  });
  assert.equal(firestore.store.events.evt_target, undefined);
  assert.equal(firestore.store.eventBanners.evt_target, undefined);
  assert.equal(Object.keys(firestore.store.attendees.evt_target).length, 0);
  assert.equal(Object.keys(firestore.store.comments.evt_target).length, 0);
  assert.equal(firestore.store.eventMemories.mem_1, undefined);
  assert.equal(firestore.store.eventInvitations.evt_target_u3, undefined);
  assert.equal(firestore.store.notifications.notif_evt, undefined);
  // Notification with targetType=POST must NOT be deleted even if targetId matches.
  assert.ok(firestore.store.notifications.notif_post);
});

test("9. Safety reports referencing deleted cancelled event are preserved untouched", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_flagged: { status: "CANCELLED", cancelledAt: daysAgoIso(50) },
    },
    reports: {
      rep_1: { targetType: "EVENT", targetId: "evt_flagged", reason: "HARASSMENT" },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 1);
  assert.equal(firestore.store.events.evt_flagged, undefined);
  assert.deepEqual(firestore.store.reports.rep_1, {
    targetType: "EVENT",
    targetId: "evt_flagged",
    reason: "HARASSMENT",
  });
});

test("10. Other users' profiles, posts, activities, conversations, meetings, and friendships are preserved", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_old: { status: "CANCELLED", cancelledAt: daysAgoIso(60), hostId: "u_host" },
    },
    users: { u_host: { displayName: "Host" }, u_guest: { displayName: "Guest" } },
    publicProfiles: { u_host: { username: "host" } },
    posts: { post_1: { authorId: "u_host", text: "Hello" } },
    activities: { act_1: { creatorId: "u_guest", title: "Walk" } },
    conversations: { conv_1: { participants: ["u_host", "u_guest"] } },
    meetings: { meet_1: { eventId: "evt_old", participants: ["u_host", "u_guest"] } },
    friendships: { fr_1: { sourceMeetingId: "meet_1" } },
  });

  await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(firestore.store.events.evt_old, undefined);
  assert.ok(firestore.store.users.u_host);
  assert.ok(firestore.store.users.u_guest);
  assert.ok(firestore.store.publicProfiles.u_host);
  assert.ok(firestore.store.posts.post_1);
  assert.ok(firestore.store.activities.act_1);
  assert.ok(firestore.store.conversations.conv_1);
  assert.ok(firestore.store.meetings.meet_1);
  assert.ok(firestore.store.friendships.fr_1);
});

test("11. Unrelated events and their children are preserved", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_old: { status: "CANCELLED", cancelledAt: daysAgoIso(45) },
      evt_keep: { status: "ACTIVE", title: "Keep Me" },
    },
    eventBanners: {
      evt_old: { eventId: "evt_old" },
      evt_keep: { eventId: "evt_keep" },
    },
    attendees: {
      evt_old: { u1: { userId: "u1" } },
      evt_keep: { u1: { userId: "u1" } },
    },
    comments: {
      evt_old: { c1: { authorId: "u1" } },
      evt_keep: { c2: { authorId: "u1" } },
    },
    eventMemories: {
      m_old: { eventId: "evt_old" },
      m_keep: { eventId: "evt_keep" },
    },
    eventInvitations: {
      i_old: { eventId: "evt_old" },
      i_keep: { eventId: "evt_keep" },
    },
    notifications: {
      n_old: { targetType: "EVENT", targetId: "evt_old" },
      n_keep: { targetType: "EVENT", targetId: "evt_keep" },
    },
  });

  await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(firestore.store.events.evt_old, undefined);
  assert.ok(firestore.store.events.evt_keep);
  assert.ok(firestore.store.eventBanners.evt_keep);
  assert.ok(firestore.store.attendees.evt_keep.u1);
  assert.ok(firestore.store.comments.evt_keep.c2);
  assert.ok(firestore.store.eventMemories.m_keep);
  assert.ok(firestore.store.eventInvitations.i_keep);
  assert.ok(firestore.store.notifications.n_keep);
});

test("12. Event restored to ACTIVE before final recheck is NOT deleted", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_restored: { status: "CANCELLED", cancelledAt: daysAgoIso(40), hasBanner: false },
    },
    onBeforeGetEventRecheck: (eventId, store) => {
      if (eventId === "evt_restored") {
        store.events[eventId].status = "ACTIVE";
        delete store.events[eventId].cancelledAt;
      }
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.eventsDeleted, 0);
  assert.equal(report.skipped.statusChangedOrRestored, 1);
  assert.equal(firestore.store.events.evt_restored.status, "ACTIVE");
});

test("13. Failed child batch delete preserves parent and retries cleanly on next run", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_retry: { status: "CANCELLED", cancelledAt: daysAgoIso(35), hasBanner: false },
    },
    comments: {
      evt_retry: { c1: { authorId: "u1" } },
    },
    failNextCommitCount: 1,
  });

  const run1 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });
  assert.equal(run1.status, "PARTIAL_RETRYABLE");
  assert.equal(run1.eventsDeleted, 0);
  assert.equal(run1.hasMore, true);
  assert.ok(firestore.store.events.evt_retry);
  assert.ok(firestore.store.comments.evt_retry.c1);
  assert.equal(
    firestore.store.maintenanceState[MAINTENANCE_STATE_ID].data.inProgressEventId,
    "evt_retry"
  );

  const run2 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS + 60_000,
    dryRun: false,
    retentionDays: 30,
  });
  assert.equal(run2.status, "COMPLETED");
  assert.equal(run2.eventsDeleted, 1);
  assert.equal(firestore.store.events.evt_retry, undefined);
  assert.equal(Object.keys(firestore.store.comments.evt_retry).length, 0);
  assert.equal(
    firestore.store.maintenanceState[MAINTENANCE_STATE_ID].data.inProgressEventId,
    null
  );
});

test("14. Cursor-based pagination advances deterministically across multiple pages", async () => {
  const events = {};
  for (let i = 1; i <= 5; i++) {
    events[`evt_0${i}`] = {
      status: "CANCELLED",
      cancelledAt: daysAgoIso(60 - i),
      hasBanner: false,
    };
  }
  const firestore = createFakeFirestore({ events });

  const run1 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
    eventPageSize: 2,
    maxSubrequests: 40,
  });

  assert.equal(run1.eventsDeleted, 2);
  assert.equal(run1.hasMore, true);
  assert.equal(firestore.store.events.evt_01, undefined);
  assert.equal(firestore.store.events.evt_02, undefined);
  assert.ok(firestore.store.events.evt_03);

  const run2 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS + 60_000,
    dryRun: false,
    retentionDays: 30,
    eventPageSize: 2,
    maxSubrequests: 40,
  });

  assert.equal(run2.eventsDeleted, 2);
  assert.equal(run2.hasMore, true);
  assert.equal(firestore.store.events.evt_03, undefined);
  assert.equal(firestore.store.events.evt_04, undefined);
  assert.ok(firestore.store.events.evt_05);

  const run3 = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS + 120_000,
    dryRun: false,
    retentionDays: 30,
    eventPageSize: 2,
    maxSubrequests: 40,
  });

  assert.equal(run3.eventsDeleted, 1);
  assert.equal(run3.hasMore, false);
  assert.equal(firestore.store.events.evt_05, undefined);
  assert.equal(firestore.store.maintenanceState[MAINTENANCE_STATE_ID].data.cursorEventId, null);
});

test("15. Large event spans multiple scheduled invocations without losing progress", async () => {
  const comments = {};
  for (let i = 1; i <= 5; i++) {
    comments[`c_${i}`] = { authorId: "u1" };
  }
  const firestore = createFakeFirestore({
    events: {
      evt_big: { status: "CANCELLED", cancelledAt: daysAgoIso(45), hasBanner: true },
    },
    eventBanners: { evt_big: { eventId: "evt_big" } },
    comments: { evt_big: comments },
  });

  const runs = [];
  for (let i = 0; i < 5; i++) {
    const res = await runCancelledEventCleanup({
      firestore,
      nowMs: BASE_NOW_MS + i * 60_000,
      dryRun: false,
      retentionDays: 30,
      childBatchSize: 2,
    });
    runs.push(res);
    if (!res.hasMore && !firestore.store.events.evt_big) break;
  }

  assert.ok(runs.length >= 3);
  assert.equal(runs[0].eventsDeleted, 0);
  assert.equal(runs[0].hasMore, true);
  assert.equal(runs[runs.length - 1].eventsDeleted, 1);
  assert.equal(runs[runs.length - 1].hasMore, false);
  assert.equal(firestore.store.events.evt_big, undefined);
  assert.equal(firestore.store.eventBanners.evt_big, undefined);
  assert.equal(Object.keys(firestore.store.comments.evt_big).length, 0);
});

test("16. Concurrent invocation protection via durable lease lock", async () => {
  const firestore = createFakeFirestore({
    maintenanceState: {
      [MAINTENANCE_STATE_ID]: {
        updateTime: "v1",
        data: {
          lockedUntil: new Date(BASE_NOW_MS + LOCK_LEASE_MS).toISOString(),
          ownerRunId: "other_active_run",
        },
      },
    },
    events: {
      evt_old: { status: "CANCELLED", cancelledAt: daysAgoIso(40) },
    },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  assert.equal(report.status, "SKIPPED_LOCKED");
  assert.equal(report.eventsDeleted, 0);
  assert.ok(firestore.store.events.evt_old);
});

test("17. Strict compliance with Cloudflare Workers Free 50-subrequest limit", async () => {
  const events = {};
  for (let i = 1; i <= 10; i++) {
    events[`evt_${String(i).padStart(2, "0")}`] = {
      status: "CANCELLED",
      cancelledAt: daysAgoIso(60 - i),
      hasBanner: true,
    };
  }
  const firestore = createFakeFirestore({ events });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
    eventPageSize: 10,
    maxSubrequests: MAX_SUBREQUESTS_PER_RUN,
    initialSubrequestsUsed: 1,
  });

  assert.ok(report.subrequestsUsed <= MAX_SUBREQUESTS_PER_RUN);
  assert.ok(report.subrequestsUsed < 50);
  assert.equal(report.hasMore, true);
});

test("18. Parent event is deleted strictly AFTER all child batch deletes and banner delete", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_order: { status: "CANCELLED", cancelledAt: daysAgoIso(40), hasBanner: true },
    },
    eventBanners: { evt_order: { eventId: "evt_order" } },
    comments: { evt_order: { c1: { authorId: "u1" } } },
    attendees: { evt_order: { u1: { userId: "u1" } } },
  });

  await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: false,
    retentionDays: 30,
  });

  const commitIdx = firestore.ops.findIndex((o) => o.op === "commitEventCleanupDeletes");
  const bannerIdx = firestore.ops.findIndex((o) => o.op === "deleteEventBanner");
  const parentDeleteIdx = firestore.ops.findIndex((o) => o.op === "deleteEventDoc");
  const recheckIdx = firestore.ops.findIndex(
    (o, idx) => o.op === "getEvent" && idx > bannerIdx
  );

  assert.ok(commitIdx >= 0);
  assert.ok(bannerIdx > commitIdx);
  assert.ok(recheckIdx > bannerIdx);
  assert.ok(parentDeleteIdx > recheckIdx);
});

// --- Additional Security & Integration Tests ---

test("Dry-run mode performs zero destructive writes or lease updates", async () => {
  const firestore = createFakeFirestore({
    events: {
      evt_old: { status: "CANCELLED", cancelledAt: daysAgoIso(45), hasBanner: true },
      evt_missing: { status: "CANCELLED" },
    },
    eventBanners: { evt_old: { eventId: "evt_old" } },
    comments: { evt_old: { c1: { authorId: "u1" } } },
  });

  const report = await runCancelledEventCleanup({
    firestore,
    nowMs: BASE_NOW_MS,
    dryRun: true,
    retentionDays: 30,
  });

  assert.equal(report.dryRun, true);
  assert.equal(report.eventsEligible, 1);
  assert.equal(report.eventsDeleted, 0);
  assert.equal(report.identifiedChildren.comments, 1);
  assert.equal(report.identifiedChildren.eventBanners, 1);
  assert.equal(report.skipped.missingCancelledAt, 1);
  assert.equal(report.estimatedBatchesRequired, 1);
  assert.ok(firestore.store.events.evt_old);
  assert.ok(firestore.store.comments.evt_old.c1);
  assert.ok(firestore.store.eventBanners.evt_old);
  assert.equal(
    firestore.ops.some(
      (o) =>
        o.op === "commitEventCleanupDeletes" ||
        o.op === "deleteEventBanner" ||
        o.op === "deleteEventDoc" ||
        o.op === "createMaintenanceStateAtomic" ||
        o.op === "patchMaintenanceState"
    ),
    false
  );
});

test("FirestoreRestClient strictly blocks disallowed collections and parent deletes in batch cleanup", async () => {
  let calledFetch = false;
  const client = new FirestoreRestClient({
    projectId: "project-life-1066c",
    databaseId: "(default)",
    accessToken: "fake-token",
    fetchFn: async () => {
      calledFetch = true;
      return new Response("{}", { status: 200 });
    },
  });

  const forbiddenPaths = [
    "reports/rep_1",
    "users/u1",
    "publicProfiles/u1",
    "conversations/c1",
    "meetings/m1",
    "friendships/f1",
    "posts/p1",
    "activities/a1",
    "events/evt_1", // parent doc must never be in child batch commit
  ];

  for (const forbidden of forbiddenPaths) {
    await assert.rejects(
      () => client.commitEventCleanupDeletes([forbidden]),
      /Disallowed document path/
    );
  }
  assert.equal(calledFetch, false);
});

test("Worker scheduled() respects CANCELLED_EVENT_CLEANUP_ENABLED=false with zero external calls", async () => {
  let oauthCalled = false;
  let firestoreCreated = false;
  const handler = createWorkerHandler({
    getGoogleAccessToken: async () => {
      oauthCalled = true;
      return "token";
    },
    createFirestore: () => {
      firestoreCreated = true;
      return createFakeFirestore();
    },
  });

  await handler.scheduled({}, { CANCELLED_EVENT_CLEANUP_ENABLED: "false" }, null);
  assert.equal(oauthCalled, false);
  assert.equal(firestoreCreated, false);
});

test("Worker exposes no unauthenticated HTTP route for cancelled-event cleanup", async () => {
  const handler = createWorkerHandler();
  const res = await handler.fetch(
    new Request("https://worker.example.com/v1/events/cleanup", { method: "POST" }),
    {}
  );
  assert.equal(res.status, 404);
});
