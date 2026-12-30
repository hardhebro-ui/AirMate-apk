import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

import { createWorkerHandler } from "../src/index.js";
import { FirestoreRestClient } from "../src/firestoreRest.js";
import { FirebaseAdminAuthClient } from "../src/firebaseAdminAuth.js";
import {
  EMAIL_TEMPLATES,
  inspectEmailReadiness,
  renderLifecycleEmail,
  sendLifecycleEmail,
} from "../src/emailProvider.js";
import {
  assertRecentAuth,
  buildSharedEventAnonymizePatch,
  claimDeletionRequestForProcessing,
  CLEANUP_STAGES,
  CONFLICT_BACKOFF_MS,
  DAY_MS,
  DELETION_STATUS,
  enqueueAndAttemptEmail,
  requestAccountDeletion,
  resolveAuthoritativeEmail,
  runScheduledAccountDeletion,
} from "../src/accountDeletion.js";

const PROJECT_ID = "project-life-1066c";
const BASE_NOW_MS = Date.parse("2026-12-30T10:00:00.000Z");

/**
 * In-memory Firestore double with strict updateTime CAS preconditions for concurrency tests.
 */
function makeDeletionFakeFirestore(seed = {}) {
  const docs = new Map();
  let versionCounter = 1;
  const nextVersion = () => `2026-12-30T10:00:${String(versionCounter++).padStart(2, "0")}.000000Z`;

  for (const [docPath, data] of Object.entries(seed)) {
    docs.set(docPath, {
      data: structuredClone(data),
      updateTime: nextVersion(),
    });
  }

  const normalizeValue = (v) => (v instanceof Date ? v.toISOString() : v);
  const normalizeObj = (obj) => {
    const out = {};
    for (const [k, v] of Object.entries(obj || {})) {
      if (v !== undefined) out[k] = normalizeValue(v);
    }
    return out;
  };

  const getEntry = (p) => {
    const e = docs.get(p);
    if (!e) return null;
    return {
      id: p.split("/").pop(),
      path: p,
      data: structuredClone(e.data),
      updateTime: e.updateTime,
    };
  };

  const patchEntry = (p, fields, updateTimePrecondition = null) => {
    const existing = docs.get(p);
    if (!existing) {
      if (updateTimePrecondition) return { updated: false, conflict: true };
      docs.set(p, { data: normalizeObj(fields), updateTime: nextVersion() });
      return { updated: true, conflict: false };
    }
    if (updateTimePrecondition && existing.updateTime !== updateTimePrecondition) {
      return { updated: false, conflict: true };
    }
    existing.data = { ...existing.data, ...normalizeObj(fields) };
    existing.updateTime = nextVersion();
    return { updated: true, conflict: false };
  };

  const createEntry = (p, payload) => {
    if (docs.has(p)) return { created: false, conflict: true };
    const updateTime = nextVersion();
    docs.set(p, { data: normalizeObj(payload), updateTime });
    return { created: true, conflict: false, id: p.split("/").pop(), updateTime };
  };

  const filterBy = (prefix, predicate, limit = 50, depth = null, opts = {}) => {
    const out = [];
    for (const [p, entry] of docs.entries()) {
      if (prefix && !p.startsWith(prefix)) continue;
      if (depth !== null && p.split("/").length !== depth) continue;
      if (predicate(p, entry.data)) {
        out.push({
          id: p.split("/").pop(),
          path: p,
          data: structuredClone(entry.data),
          updateTime: entry.updateTime,
        });
      }
    }
    if (opts.sortByName) {
      out.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
    }
    let sliced = out;
    if (opts.cursorDocId) {
      sliced = sliced.filter((row) => row.id > opts.cursorDocId);
    }
    return sliced.slice(0, limit);
  };

  const deletedPaths = [];
  const updatedMeetings = [];
  const scrubbedMeetings = [];
  const scrubbedFriendships = [];
  const anonymizedEvents = [];
  const deletedBanners = [];

  return {
    _docs: docs,
    _deletedPaths: deletedPaths,
    _updatedMeetings: updatedMeetings,
    _scrubbedMeetings: scrubbedMeetings,
    _scrubbedFriendships: scrubbedFriendships,
    _anonymizedEvents: anonymizedEvents,
    _deletedBanners: deletedBanners,

    async getAccountDeletionRequest(uid) {
      return getEntry(`accountDeletionRequests/${uid}`);
    },
    async createAccountDeletionRequestAtomic(uid, payload) {
      return createEntry(`accountDeletionRequests/${uid}`, payload);
    },
    async patchAccountDeletionRequest(uid, fields, updateTime = null) {
      return patchEntry(`accountDeletionRequests/${uid}`, fields, updateTime);
    },
    async listAccountDeletionRequestsByStatusBefore(status, cutoffIso, limit = 5) {
      const cutoffMs = Date.parse(cutoffIso);
      return filterBy(
        "accountDeletionRequests/",
        (_p, d) => d.status === status && Date.parse(d.scheduledDeletionAt) <= cutoffMs,
        1000,
        2
      )
        .sort((a, b) => Date.parse(a.data.scheduledDeletionAt) - Date.parse(b.data.scheduledDeletionAt))
        .slice(0, limit);
    },
    async listPendingDeletionRemindersInWindow(nowIso, cutoffIso, limit = 5, cursor = null) {
      const nowMs = Date.parse(nowIso);
      const cutoffMs = Date.parse(cutoffIso);
      const rows = filterBy(
        "accountDeletionRequests/",
        (_p, d) => {
          const ms = Date.parse(d.scheduledDeletionAt);
          return d.status === "PENDING" && ms > nowMs && ms <= cutoffMs;
        },
        1000,
        2
      ).sort((a, b) => {
        const diff = Date.parse(a.data.scheduledDeletionAt) - Date.parse(b.data.scheduledDeletionAt);
        if (diff !== 0) return diff;
        return a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
      });
      const filtered = cursor && cursor.scheduledDeletionAt && cursor.id
        ? rows.filter((r) => {
            const diff = Date.parse(r.data.scheduledDeletionAt) - Date.parse(cursor.scheduledDeletionAt);
            return diff > 0 || (diff === 0 && r.id > cursor.id);
          })
        : rows;
      return filtered.slice(0, limit);
    },
    async listAccountDeletionRequestsByStatus(status, limit = 10) {
      return filterBy("accountDeletionRequests/", (_p, d) => d.status === status, limit, 2);
    },

    async getEmailOutboxItem(eventId) {
      return getEntry(`emailOutbox/${eventId}`);
    },
    async createEmailOutboxAtomic(eventId, payload) {
      return createEntry(`emailOutbox/${eventId}`, payload);
    },
    async patchEmailOutbox(eventId, fields, updateTime = null) {
      return patchEntry(`emailOutbox/${eventId}`, fields, updateTime);
    },
    async listRetryableEmailOutbox(nowIso, limit = 5, status = "PENDING") {
      const nowMs = Date.parse(nowIso);
      return filterBy(
        "emailOutbox/",
        (_p, d) => d.status === status && Date.parse(d.nextAttemptAt) <= nowMs,
        limit,
        2
      );
    },

    async listEventInvitationsForInvitee(uid, limit = 20) {
      return filterBy("eventInvitations/", (_p, d) => d.inviteeId === uid, limit, 2);
    },
    async listEventInvitationsForHost(uid, limit = 20) {
      return filterBy("eventInvitations/", (_p, d) => d.hostId === uid, limit, 2);
    },
    async listEventInvitationsByEventId(eventId, limit = 20) {
      return filterBy("eventInvitations/", (_p, d) => d.eventId === eventId, limit, 2);
    },
    async listEventCommentsByAuthor(uid, limit = 20) {
      return filterBy(
        "events/",
        (p, d) => /^events\/[^/]+\/comments\/[^/]+$/.test(p) && d.authorId === uid,
        limit,
        4
      );
    },
    async listPostLikesByUser(uid, limit = 8) {
      return filterBy(
        "posts/",
        (p, d) => /^posts\/[^/]+\/likes\/[^/]+$/.test(p) && d.userId === uid,
        limit,
        4
      );
    },
    async deletePostLikeAndDecrementCount(postId, uid) {
      const likePath = `posts/${postId}/likes/${uid}`;
      if (!docs.delete(likePath)) return false;
      deletedPaths.push(likePath);
      const post = docs.get(`posts/${postId}`);
      if (post && typeof post.data.likesCount === "number" && post.data.likesCount > 0) {
        post.data.likesCount -= 1;
      }
      return true;
    },
    async listPostsByAuthor(uid, limit = 5) {
      return filterBy("posts/", (_p, d) => d.authorId === uid, limit, 2);
    },
    async listPostLikesPage(postId, limit = 20) {
      return filterBy(`posts/${postId}/likes/`, () => true, limit, 4);
    },
    async listActivitiesByCreator(uid, limit = 20) {
      return filterBy("activities/", (_p, d) => d.creatorId === uid, limit, 2);
    },
    async listEventMemoriesByAuthor(uid, limit = 20) {
      return filterBy("eventMemories/", (_p, d) => d.authorId === uid, limit, 2);
    },
    async listEventsByHost(uid, limit = 10, cursorDocId = null) {
      return filterBy("events/", (_p, d) => d.hostId === uid, limit, 2, {
        sortByName: true,
        cursorDocId,
      });
    },
    async listApprovedEventAttendees(eventId, limit = 2) {
      return filterBy(
        `events/${eventId}/attendees/`,
        (_p, d) => d.status === "APPROVED",
        limit,
        4
      );
    },
    async listEventAttendeesPage(eventId, limit = 20) {
      return filterBy(`events/${eventId}/attendees/`, () => true, limit, 4);
    },
    async listEventCommentsPage(eventId, limit = 20) {
      return filterBy(`events/${eventId}/comments/`, () => true, limit, 4);
    },
    async deleteEventBanner(eventId) {
      deletedBanners.push(eventId);
      return docs.delete(`eventBanners/${eventId}`);
    },
    async anonymizeSharedEvent(eventId, fieldsToSet, fieldPathsToDelete, updateTime = null) {
      const existing = docs.get(`events/${eventId}`);
      if (!existing) return { updated: false, notFound: true, conflict: false };
      if (updateTime && existing.updateTime !== updateTime) {
        return { updated: false, conflict: true };
      }
      const next = { ...existing.data, ...normalizeObj(fieldsToSet) };
      for (const k of fieldPathsToDelete || []) {
        delete next[k];
      }
      existing.data = next;
      existing.updateTime = nextVersion();
      anonymizedEvents.push({ eventId, fieldsToSet: normalizeObj(fieldsToSet), fieldPathsToDelete });
      return { updated: true, conflict: false };
    },
    async listMeetingsForParticipant(uid, limit = 25, cursorDocId = null) {
      return filterBy(
        "meetings/",
        (_p, d) => Array.isArray(d.participantUids) && d.participantUids.includes(uid),
        limit,
        2,
        { sortByName: true, cursorDocId }
      );
    },
    async updateMeetingForDeletion(meetingId, status, updatedAtIso, updateTime = null, extraIdentityFields = {}) {
      const patch = { status, updatedAt: updatedAtIso };
      for (const k of ["requesterName", "hostName"]) {
        if (extraIdentityFields && extraIdentityFields[k] === "Deleted member") {
          patch[k] = "Deleted member";
        }
      }
      const res = patchEntry(`meetings/${meetingId}`, patch, updateTime);
      if (res.updated) updatedMeetings.push({ meetingId, status, extraIdentityFields: { ...extraIdentityFields } });
      return res;
    },
    async scrubMeetingIdentityFields(meetingId, extraIdentityFields, updatedAtIso, updateTime = null) {
      const patch = { updatedAt: updatedAtIso };
      for (const k of ["requesterName", "hostName"]) {
        if (extraIdentityFields && extraIdentityFields[k] === "Deleted member") {
          patch[k] = "Deleted member";
        }
      }
      const res = patchEntry(`meetings/${meetingId}`, patch, updateTime);
      if (res.updated) scrubbedMeetings.push({ meetingId, patch });
      return res;
    },
    async listFriendshipsForParticipant(uid, limit = 15, cursorDocId = null) {
      return filterBy(
        "friendships/",
        (_p, d) => Array.isArray(d.participantUids) && d.participantUids.includes(uid),
        limit,
        2,
        { sortByName: true, cursorDocId }
      );
    },
    async scrubFriendshipIdentityFields(friendshipId, extraIdentityFields, updatedAtIso, updateTime = null) {
      const patch = { updatedAt: updatedAtIso };
      for (const k of ["requesterName", "recipientName"]) {
        if (extraIdentityFields && extraIdentityFields[k] === "Deleted member") {
          patch[k] = "Deleted member";
        }
      }
      const res = patchEntry(`friendships/${friendshipId}`, patch, updateTime);
      if (res.updated) scrubbedFriendships.push({ friendshipId, patch });
      return res;
    },
    async listNotificationsForUser(uid, limit = 20) {
      return filterBy("notifications/", (_p, d) => d.userId === uid, limit, 2);
    },
    async listUserSubcollectionPage(uid, sub, limit = 20) {
      return filterBy(`users/${uid}/${sub}/`, () => true, limit, 4);
    },
    async listUsernamesForUser(uid, limit = 10) {
      return filterBy("usernames/", (_p, d) => d.userId === uid, limit, 2);
    },
    async commitAccountDeletionDeletes(paths) {
      for (const p of paths) {
        if (docs.delete(p)) deletedPaths.push(p);
      }
      return paths.length;
    },
  };
}

function makeEnv(overrides = {}) {
  return {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: "(default)",
    AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON: "{}",
    ACCOUNT_DELETION_GRACE_ENABLED: "true",
    ACCOUNT_DELETION_PROCESSING_ENABLED: "true",
    ACCOUNT_DELETION_DRY_RUN: "false",
    ACCOUNT_DELETION_EMAIL_DRY_RUN: "false",
    ACCOUNT_DELETION_GRACE_DAYS: "7",
    ...overrides,
  };
}

function makeHandler({ fs, authClaims, nowMsRef, authAdmin, fetchFn, rejectAuth = false }) {
  return createWorkerHandler({
    verifyFirebaseIdToken: async () => {
      if (rejectAuth) {
        const err = new Error("Expired");
        err.status = 401;
        throw err;
      }
      return typeof authClaims === "function" ? authClaims() : authClaims;
    },
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    createAuthAdmin: () => authAdmin,
    fetchFn: fetchFn || (async () => new Response(JSON.stringify({ id: "msg_1" }), { status: 200 })),
    nowProvider: () => new Date(nowMsRef.value),
  });
}

test("POST /v1/account/deletion/request validates auth, rejects client overrides, honors disabled flag, and starts server-authoritative 7-day grace period idempotently", async () => {
  const nowMsRef = { value: BASE_NOW_MS };
  const fs = makeDeletionFakeFirestore({
    "users/alice": { displayName: "Alice", email: "alice@example.com" },
    "posts/p1": { authorId: "alice", text: "Keep intact during grace" },
  });
  let authDeleted = false;
  const authAdmin = {
    lookupAuthUser: async (uid) => ({ uid, email: "alice@example.com", emailVerified: true }),
    deleteAuthUser: async () => {
      authDeleted = true;
      return { deleted: true, alreadyDeleted: false };
    },
  };
  const emailsSent = [];
  const fetchFn = async (url, init) => {
    if (String(url).includes("api.resend.com")) {
      emailsSent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({ id: "resend_req_1" }), { status: 200 });
    }
    return new Response("{}", { status: 404 });
  };
  let staleAuth = false;
  const handler = makeHandler({
    fs,
    nowMsRef,
    authAdmin,
    fetchFn,
    authClaims: () => ({
      uid: "alice",
      authTime: Math.floor(nowMsRef.value / 1000) - (staleAuth ? 901 : 30),
      rawAuthTime: Math.floor(nowMsRef.value / 1000) - (staleAuth ? 901 : 30),
      email: "alice@example.com",
    }),
  });

  const envWithEmail = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
  });

  // Disabled flag blocks requests safely
  const disabledRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/request", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    makeEnv({ ACCOUNT_DELETION_GRACE_ENABLED: "false" })
  );
  assert.equal(disabledRes.status, 503);
  assert.equal((await disabledRes.json()).errorCode, "DELETION_GRACE_DISABLED");

  // Client-supplied UID/email/deadline rejected
  for (const badBody of [{ uid: "bob" }, { email: "evil@x.com" }, { scheduledDeletionAt: "2020-01-01T00:00:00Z" }]) {
    const res = await handler.fetch(
      new Request("https://worker.example.com/v1/account/deletion/request", {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
        body: JSON.stringify(badBody),
      }),
      envWithEmail
    );
    assert.equal(res.status, 400);
  }

  // Stale auth_time rejected
  staleAuth = true;
  const staleRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/request", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    envWithEmail
  );
  assert.equal(staleRes.status, 403);
  assert.equal((await staleRes.json()).errorCode, "RECENT_LOGIN_REQUIRED");
  staleAuth = false;

  // Initial valid request succeeds and sets scheduledDeletionAt = now + 7 days
  const reqRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/request", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    envWithEmail
  );
  assert.equal(reqRes.status, 200);
  const reqJson = await reqRes.json();
  assert.equal(reqJson.status, DELETION_STATUS.PENDING);
  assert.equal(reqJson.canRestore, true);
  assert.equal(reqJson.alreadyPending, false);
  assert.equal(reqJson.emailStatus, "SENT");
  assert.equal(
    reqJson.scheduledDeletionAt,
    new Date(BASE_NOW_MS + 7 * DAY_MS).toISOString()
  );
  assert.equal(emailsSent.length, 1);
  assert.equal(emailsSent[0].to[0], "alice@example.com");
  assert.equal(authDeleted, false);
  assert.equal(fs._docs.has("users/alice"), true);
  assert.equal(fs._docs.has("posts/p1"), true);

  // Repeated request 2 hours later is idempotent and does NOT reset deadline or re-send email
  nowMsRef.value += 2 * 60 * 60 * 1000;
  const repeatRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/request", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    envWithEmail
  );
  assert.equal(repeatRes.status, 200);
  const repeatJson = await repeatRes.json();
  assert.equal(repeatJson.alreadyPending, true);
  assert.equal(repeatJson.scheduledDeletionAt, new Date(BASE_NOW_MS + 7 * DAY_MS).toISOString());
  assert.equal(emailsSent.length, 1);

  // GET status exposes only safe public fields (no emailSnapshot, no lease owner)
  const statusRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/status", {
      method: "GET",
      headers: { Authorization: "Bearer tok" },
    }),
    envWithEmail
  );
  assert.equal(statusRes.status, 200);
  const statusJson = await statusRes.json();
  assert.equal(statusJson.status, "PENDING");
  assert.equal(statusJson.canRestore, true);
  assert.ok(!("emailSnapshot" in statusJson));
  assert.ok(!("processingLeaseOwner" in statusJson));
});

test("Account restoration succeeds before deadline, is idempotent, and fails cleanly after deadline or during PROCESSING", async () => {
  const nowMsRef = { value: BASE_NOW_MS };
  const scheduledIso = new Date(BASE_NOW_MS + 7 * DAY_MS).toISOString();
  const fs = makeDeletionFakeFirestore({
    "users/alice": { displayName: "Alice" },
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      graceDays: 7,
      requestedAt: new Date(BASE_NOW_MS).toISOString(),
      scheduledDeletionAt: scheduledIso,
      emailSnapshot: "alice@example.com",
    },
  });
  const sentEmails = [];
  const handler = makeHandler({
    fs,
    nowMsRef,
    authAdmin: { lookupAuthUser: async () => null, deleteAuthUser: async () => ({ deleted: true }) },
    authClaims: { uid: "alice", authTime: Math.floor(BASE_NOW_MS / 1000) },
    fetchFn: async (_url, init) => {
      sentEmails.push(JSON.parse(init.body));
      return new Response(JSON.stringify({ id: "restore_msg_1" }), { status: 200 });
    },
  });
  const env = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
  });

  // Restore before deadline succeeds
  const res1 = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/cancel", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    env
  );
  assert.equal(res1.status, 200);
  const j1 = await res1.json();
  assert.equal(j1.status, DELETION_STATUS.RESTORED);
  assert.equal(j1.alreadyRestored, false);
  assert.equal(fs._docs.has("users/alice"), true);
  assert.equal(sentEmails.length, 1);

  // Repeat restore is idempotent
  const res2 = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/cancel", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    env
  );
  assert.equal(res2.status, 200);
  assert.equal((await res2.json()).alreadyRestored, true);
  assert.equal(sentEmails.length, 1);

  // Expired pending request cannot be restored
  fs._docs.set("accountDeletionRequests/alice", {
    data: {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 2,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 1000).toISOString(),
    },
    updateTime: "2026-12-30T11:00:00.000000Z",
  });
  const expiredRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/cancel", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    env
  );
  assert.equal(expiredRes.status, 409);
  assert.equal((await expiredRes.json()).errorCode, "DELETION_GRACE_EXPIRED");

  // Processing request cannot be restored
  fs._docs.set("accountDeletionRequests/alice", {
    data: {
      uid: "alice",
      status: DELETION_STATUS.PROCESSING,
      requestVersion: 2,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 1000).toISOString(),
    },
    updateTime: "2026-12-30T11:05:00.000000Z",
  });
  const procRes = await handler.fetch(
    new Request("https://worker.example.com/v1/account/deletion/cancel", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    }),
    env
  );
  assert.equal(procRes.status, 409);
  assert.equal((await procRes.json()).errorCode, "DELETION_ALREADY_PROCESSING");
});

test("Concurrency: atomic updateTime lease prevents two workers from double-claiming and blocks stale lease conflict", async () => {
  const dueIso = new Date(BASE_NOW_MS - 60_000).toISOString();
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      scheduledDeletionAt: dueIso,
      attemptCount: 0,
    },
  });

  // Read snapshot twice simulating two competing workers observing same updateTime
  const snapA = await fs.getAccountDeletionRequest("alice");
  const snapB = await fs.getAccountDeletionRequest("alice");
  assert.equal(snapA.updateTime, snapB.updateTime);

  const claimA = await claimDeletionRequestForProcessing({
    firestore: fs,
    candidate: snapA,
    nowMs: BASE_NOW_MS,
    runId: "worker_A",
  });
  const claimB = await claimDeletionRequestForProcessing({
    firestore: fs,
    candidate: snapB,
    nowMs: BASE_NOW_MS,
    runId: "worker_B",
  });

  assert.equal(claimA.claimed, true);
  assert.equal(claimB.claimed, false);
  assert.equal(claimB.reason, "CONFLICT");

  // Active lease prevents fresh claim
  const freshSnap = await fs.getAccountDeletionRequest("alice");
  const activeCheck = await claimDeletionRequestForProcessing({
    firestore: fs,
    candidate: freshSnap,
    nowMs: BASE_NOW_MS + 60_000,
    runId: "worker_C",
  });
  assert.equal(activeCheck.claimed, false);
  assert.equal(activeCheck.reason, "LEASE_ACTIVE");

  // Expired lease allows takeover cleanly
  const takeover = await claimDeletionRequestForProcessing({
    firestore: fs,
    candidate: freshSnap,
    nowMs: BASE_NOW_MS + 15 * 60_000,
    runId: "worker_C",
  });
  assert.equal(takeover.claimed, true);
  assert.equal(takeover.doc.data.processingLeaseOwner, "worker_C");
  assert.equal(takeover.doc.data.attemptCount, 2);
});

test("Complete scheduled deletion cleans ALL inventoried collections, preserves shared/safety records, runs Auth deletion strictly last, scrubs emailSnapshot, and sends final email", async () => {
  const dueIso = new Date(BASE_NOW_MS - 10_000).toISOString();
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: dueIso,
      currentStage: CLEANUP_STAGES[0],
      emailSnapshot: "alice@example.com",
    },
    // User records & subcollections
    "users/alice": { displayName: "Alice" },
    "users/alice/blockedUsers/bob": { blockedAt: dueIso },
    "users/alice/bookmarks/p_bob": { postId: "p_bob" },
    "users/alice/fcmTokens/tok1": { token: "fcm_1" },
    "users/alice/notificationPreferences/default": { pushEnabled: true },
    "publicProfiles/alice": { displayName: "Alice" },
    "profileImages/alice": { base64: "abc" },
    "userAvailability/alice": { isAvailable: true },
    "usernames/alice.m": { userId: "alice" },
    "usernames/bob": { userId: "bob" },
    // Notifications
    "notifications/n_alice": { userId: "alice", title: "hi" },
    "notifications/n_bob": { userId: "bob", title: "stay" },
    // Posts & likes
    "posts/p_alice": { authorId: "alice", likesCount: 1 },
    "posts/p_alice/likes/bob": { postId: "p_alice", userId: "bob" },
    "posts/p_bob": { authorId: "bob", likesCount: 2 },
    "posts/p_bob/likes/alice": { postId: "p_bob", userId: "alice" },
    "posts/p_bob/likes/bob": { postId: "p_bob", userId: "bob" },
    // Activities & memories
    "activities/a_alice": { creatorId: "alice" },
    "eventMemories/m_alice": { authorId: "alice" },
    // Invitations
    "eventInvitations/inv_invitee": { hostId: "bob", inviteeId: "alice" },
    "eventInvitations/inv_host": { hostId: "alice", inviteeId: "bob" },
    "eventInvitations/inv_other": { hostId: "bob", inviteeId: "charlie" },
    // Solo hosted event (full delete)
    "events/ev_solo": { hostId: "alice", attendeeCount: 1, status: "ACTIVE" },
    "events/ev_solo/attendees/alice": { status: "APPROVED" },
    "events/ev_solo/comments/c1": { authorId: "alice", text: "solo" },
    "eventBanners/ev_solo": { base64: "banner1" },
    // Shared hosted event (anonymize + backfill CANCELLED)
    "events/ev_shared": { hostId: "alice", hostName: "Alice", hostPhotoUrl: "url", bannerUrl: "b", hasBanner: true, attendeeCount: 3, status: "CANCELLED" },
    "events/ev_shared/attendees/bob": { status: "APPROVED" },
    "eventBanners/ev_shared": { base64: "banner2" },
    // Comment on Bob's event
    "events/ev_bob/comments/c_alice": { authorId: "alice", text: "bye" },
    "events/ev_bob/comments/c_bob": { authorId: "bob", text: "stay" },
    // Meetings
    "meetings/mt_req": { participantUids: ["alice", "bob"], requesterId: "alice", hostId: "bob", status: "PENDING" },
    "meetings/mt_host": { participantUids: ["alice", "bob"], requesterId: "bob", hostId: "alice", status: "PENDING" },
    "meetings/mt_acc": { participantUids: ["alice", "bob"], requesterId: "bob", hostId: "alice", status: "ACCEPTED" },
    "meetings/mt_done": { participantUids: ["alice", "bob"], requesterId: "bob", hostId: "alice", status: "COMPLETED" },
    // Preserved shared & safety records
    "friendships/fr_1": { participantUids: ["alice", "bob"] },
    "conversations/dm_1": { participantUids: ["alice", "bob"] },
    "conversations/dm_1/messages/msg_1": { senderId: "alice", text: "keep" },
    "reports/rep_1": { reporterId: "alice", targetId: "bad" },
  });

  const eventsOrder = [];
  const origCommit = fs.commitAccountDeletionDeletes.bind(fs);
  fs.commitAccountDeletionDeletes = async (paths) => {
    eventsOrder.push(...paths.map((p) => `del:${p}`));
    return origCommit(paths);
  };
  const authAdmin = {
    deleteAuthUser: async (uid) => {
      eventsOrder.push(`auth:${uid}`);
      // Ensure users/alice was already deleted BEFORE auth deletion!
      assert.equal(fs._docs.has("users/alice"), false);
      assert.equal(fs._docs.has("publicProfiles/alice"), false);
      return { deleted: true, alreadyDeleted: false };
    },
  };
  const sentEmails = [];
  const fetchFn = async (_url, init) => {
    sentEmails.push(JSON.parse(init.body));
    return new Response(JSON.stringify({ id: "done_msg_1" }), { status: 200 });
  };

  const env = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
  });

  // May take multiple bounded cron invocations under Workers Free subrequest budget (40)
  let finalReport;
  for (let i = 0; i < 10; i += 1) {
    finalReport = await runScheduledAccountDeletion({
      firestore: fs,
      authAdmin,
      env,
      nowMs: BASE_NOW_MS + i * 1000,
      fetchFn,
    });
    if (fs._docs.get("accountDeletionRequests/alice").data.status === DELETION_STATUS.COMPLETED) {
      break;
    }
  }

  assert.equal(finalReport.deletionsCompleted, 1);
  const reqDoc = fs._docs.get("accountDeletionRequests/alice").data;
  assert.equal(reqDoc.status, DELETION_STATUS.COMPLETED);
  assert.equal(reqDoc.emailSnapshot, null); // Scrubbed after final email sent
  assert.ok(reqDoc.finalEmailSentAt);
  assert.equal(sentEmails.length, 1);
  assert.ok(sentEmails[0].subject.includes("permanently deleted"));

  // Auth deletion ran strictly after Firestore user deletion
  const userDelIdx = eventsOrder.indexOf("del:users/alice");
  const authDelIdx = eventsOrder.indexOf("auth:alice");
  assert.ok(userDelIdx >= 0 && authDelIdx > userDelIdx);

  // Deleted docs gone
  for (const gone of [
    "users/alice",
    "users/alice/blockedUsers/bob",
    "users/alice/bookmarks/p_bob",
    "users/alice/fcmTokens/tok1",
    "users/alice/notificationPreferences/default",
    "publicProfiles/alice",
    "profileImages/alice",
    "userAvailability/alice",
    "usernames/alice.m",
    "notifications/n_alice",
    "posts/p_alice",
    "posts/p_alice/likes/bob",
    "posts/p_bob/likes/alice",
    "activities/a_alice",
    "eventMemories/m_alice",
    "eventInvitations/inv_invitee",
    "eventInvitations/inv_host",
    "events/ev_solo",
    "events/ev_solo/attendees/alice",
    "events/ev_solo/comments/c1",
    "eventBanners/ev_solo",
    "eventBanners/ev_shared",
    "events/ev_bob/comments/c_alice",
    "meetings/mt_req",
  ]) {
    assert.equal(fs._docs.has(gone), false, `Expected ${gone} to be deleted`);
  }

  // Bob's post likesCount decremented safely
  assert.equal(fs._docs.get("posts/p_bob").data.likesCount, 1);

  // Shared event anonymized and legacy CANCELLED missing cancelledAt backfilled
  const shared = fs._docs.get("events/ev_shared").data;
  assert.equal(shared.hostName, "Deleted member");
  assert.equal(shared.hasBanner, false);
  assert.equal("hostPhotoUrl" in shared, false);
  assert.equal("bannerUrl" in shared, false);
  assert.ok(shared.cancelledAt);

  // Meeting transitions applied correctly
  assert.equal(fs._docs.get("meetings/mt_host").data.status, "DECLINED");
  assert.equal(fs._docs.get("meetings/mt_acc").data.status, "CANCELLED");
  assert.equal(fs._docs.get("meetings/mt_done").data.status, "COMPLETED");

  // Shared history & safety records preserved
  for (const kept of [
    "usernames/bob",
    "notifications/n_bob",
    "posts/p_bob",
    "posts/p_bob/likes/bob",
    "eventInvitations/inv_other",
    "events/ev_bob/comments/c_bob",
    "friendships/fr_1",
    "conversations/dm_1",
    "conversations/dm_1/messages/msg_1",
    "reports/rep_1",
  ]) {
    assert.equal(fs._docs.has(kept), true, `Expected ${kept} to be preserved`);
  }
});

test("Partial failure stops before Auth deletion, persists checkpoint, and retry completes cleanly", async () => {
  const dueIso = new Date(BASE_NOW_MS - 10_000).toISOString();
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: dueIso,
      currentStage: "USER_SINGLETONS",
      emailSnapshot: "alice@example.com",
    },
    "users/alice": { displayName: "Alice" },
  });

  let failAuthOnce = true;
  let authCalls = 0;
  const authAdmin = {
    deleteAuthUser: async () => {
      authCalls += 1;
      if (failAuthOnce) {
        failAuthOnce = false;
        const err = new Error("Auth transient 503");
        err.errorCode = "INTERNAL_ERROR";
        throw err;
      }
      return { deleted: false, alreadyDeleted: true }; // USER_NOT_FOUND idempotent success
    },
  };
  const env = makeEnv();

  const r1 = await runScheduledAccountDeletion({ firestore: fs, authAdmin, env, nowMs: BASE_NOW_MS });
  assert.equal(r1.deletionsPartial, 1);
  assert.equal(authCalls, 1);
  const midState = fs._docs.get("accountDeletionRequests/alice").data;
  assert.equal(midState.status, DELETION_STATUS.PROCESSING);
  assert.equal(midState.currentStage, "AUTH_USER");
  assert.equal(midState.processingLeaseOwner, null);

  // Retry before backoff expires is safely deferred
  const tooSoon = await runScheduledAccountDeletion({ firestore: fs, authAdmin, env, nowMs: BASE_NOW_MS + 60_000 });
  assert.equal(tooSoon.deletionsDue, 0);
  assert.equal(authCalls, 1);

  // Retry after backoff expires resumes directly at AUTH_USER and finishes cleanly on USER_NOT_FOUND
  const r2 = await runScheduledAccountDeletion({
    firestore: fs,
    authAdmin,
    env,
    nowMs: BASE_NOW_MS + CONFLICT_BACKOFF_MS + 1000,
  });
  assert.equal(r2.deletionsCompleted, 1);
  assert.equal(authCalls, 2);
  assert.equal(fs._docs.get("accountDeletionRequests/alice").data.status, DELETION_STATUS.COMPLETED);
});

test("Dry-run mode and processing-disabled flag perform zero destructive writes, zero Auth deletes, and zero emails", async () => {
  const dueIso = new Date(BASE_NOW_MS - 10_000).toISOString();
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      scheduledDeletionAt: dueIso,
      emailSnapshot: "alice@example.com",
    },
    "users/alice": { displayName: "Alice" },
  });
  let authCalled = false;
  const authAdmin = {
    deleteAuthUser: async () => {
      authCalled = true;
    },
  };
  let emailCalled = false;
  const fetchFn = async () => {
    emailCalled = true;
    return new Response("{}", { status: 200 });
  };

  // Dry run reports due deletion without touching anything
  const dryReport = await runScheduledAccountDeletion({
    firestore: fs,
    authAdmin,
    env: makeEnv({ ACCOUNT_DELETION_DRY_RUN: "true" }),
    nowMs: BASE_NOW_MS,
    fetchFn,
  });
  assert.equal(dryReport.dryRun, true);
  assert.equal(dryReport.deletionsDue, 1);
  assert.equal(dryReport.deletionsClaimed, 0);
  assert.equal(fs._docs.has("users/alice"), true);
  assert.equal(authCalled, false);
  assert.equal(emailCalled, false);

  // Processing disabled ignores due deletions even when grace is enabled
  const disabledProc = await runScheduledAccountDeletion({
    firestore: fs,
    authAdmin,
    env: makeEnv({ ACCOUNT_DELETION_PROCESSING_ENABLED: "false", ACCOUNT_DELETION_DRY_RUN: "false" }),
    nowMs: BASE_NOW_MS,
    fetchFn,
  });
  assert.equal(disabledProc.deletionsDue, 0);
  assert.equal(fs._docs.has("users/alice"), true);
  assert.equal(authCalled, false);
});

test("24-hour reminder fires exactly once, email outbox never fakes delivery when unconfigured, and templates escape HTML safely", async () => {
  const in12HoursIso = new Date(BASE_NOW_MS + 12 * 60 * 60 * 1000).toISOString();
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: in12HoursIso,
      emailSnapshot: "alice@example.com",
      reminderSentAt: null,
    },
  });

  // Unconfigured email provider returns honest NOT_CONFIGURED (never SENT)
  const unconf = await sendLifecycleEmail({
    env: {},
    toEmail: "alice@example.com",
    templateKey: EMAIL_TEMPLATES.DELETION_REMINDER_24H,
    data: { scheduledDeletionAt: in12HoursIso },
  });
  assert.equal(unconf.outcome, "NOT_CONFIGURED");
  assert.equal(unconf.retryable, true);

  // Configured send marks reminderSentAt once; second cron run does not send again
  let sentCount = 0;
  const fetchFn = async () => {
    sentCount += 1;
    return new Response(JSON.stringify({ id: "rem_1" }), { status: 200 });
  };
  const env = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
    ACCOUNT_DELETION_PROCESSING_ENABLED: "false",
  });
  const r1 = await runScheduledAccountDeletion({ firestore: fs, env, nowMs: BASE_NOW_MS, fetchFn });
  assert.equal(r1.remindersSent, 1);
  assert.equal(sentCount, 1);
  const r2 = await runScheduledAccountDeletion({ firestore: fs, env, nowMs: BASE_NOW_MS + 3600_000, fetchFn });
  assert.equal(r2.remindersDue, 0);
  assert.equal(sentCount, 1);

  // HTML escaping & no forbidden secrets/tokens/unauth links
  const rendered = renderLifecycleEmail(EMAIL_TEMPLATES.DELETION_REQUESTED, {
    scheduledDeletionAt: "<script>alert(1)</script>",
  });
  assert.ok(!rendered.html.includes("<script>"));
  assert.ok(!rendered.html.includes("?token="));
  assert.ok(rendered.text.includes("Open the AirMate app and sign in"));
});

test("buildSharedEventAnonymizePatch removes stray cancelledAt on COMPLETED events and backfills missing cancelledAt on CANCELLED", () => {
  const completed = buildSharedEventAnonymizePatch(
    { status: "COMPLETED", cancelledAt: "2026-01-01T00:00:00Z" },
    BASE_NOW_MS
  );
  assert.ok(completed.fieldPathsToDelete.includes("cancelledAt"));
  assert.equal(completed.fieldsToSet.status, undefined);

  const legacyCancelled = buildSharedEventAnonymizePatch({ status: "CANCELLED" }, BASE_NOW_MS);
  assert.ok(legacyCancelled.fieldsToSet.cancelledAt instanceof Date);
  assert.equal(legacyCancelled.fieldPathsToDelete.includes("cancelledAt"), false);
});

test("FirestoreRestClient blocks protected collections from account deletion and FirebaseAdminAuthClient handles USER_NOT_FOUND idempotently", async () => {
  const rest = new FirestoreRestClient({
    projectId: PROJECT_ID,
    accessToken: "fake",
    fetchFn: async () => new Response("{}", { status: 200 }),
  });

  for (const forbidden of [
    "friendships/fr_1",
    "conversations/dm_1",
    "conversations/dm_1/messages/m1",
    "reports/rep_1",
    "notificationDeliveryLogs/log_1",
    "accountDeletionRequests/alice",
    "emailOutbox/ev_1",
    "maintenanceState/cancelledEventCleanup",
  ]) {
    await assert.rejects(
      () => rest.commitAccountDeletionDeletes([forbidden]),
      (err) => err && err.status === 400
    );
  }

  // Verify USER_NOT_FOUND treated as idempotent success without Illegal invocation
  const admin = new FirebaseAdminAuthClient({
    projectId: PROJECT_ID,
    serviceAccountJson: "{}",
    fetchFn: function strictFetch() {
      if (this !== undefined && this !== globalThis) {
        throw new TypeError("Illegal invocation");
      }
      return Promise.resolve(
        new Response(JSON.stringify({ error: { message: "USER_NOT_FOUND" } }), { status: 400 })
      );
    },
  });
  admin._getAuthAccessToken = async () => "fake_id_toolkit_token";
  const delRes = await admin.deleteAuthUser("alice");
  assert.deepEqual(delRes, { deleted: false, alreadyDeleted: true });
});

test("wrangler.toml preserves existing cancelled-event flags and keeps new account deletion flags safely disabled/dry-run", () => {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const toml = fs.readFileSync(path.join(here, "..", "wrangler.toml"), "utf8");
  assert.ok(toml.includes('CANCELLED_EVENT_RETENTION_DAYS = "30"'));
  assert.ok(toml.includes('CANCELLED_EVENT_CLEANUP_ENABLED = "false"'));
  assert.ok(toml.includes('CLEANUP_DRY_RUN = "true"'));
  assert.ok(toml.includes('ACCOUNT_DELETION_GRACE_ENABLED = "false"'));
  assert.ok(toml.includes('ACCOUNT_DELETION_PROCESSING_ENABLED = "false"'));
  assert.ok(toml.includes('ACCOUNT_DELETION_DRY_RUN = "true"'));
  assert.ok(toml.includes('ACCOUNT_DELETION_EMAIL_DRY_RUN = "true"'));
  assert.ok(toml.includes('ACCOUNT_DELETION_GRACE_DAYS = "7"'));
});

test("B-1: HOSTED_EVENTS paginates cleanly across 4 and 10 shared events, mixed solo+shared, and resumes from stageCursor", async () => {
  const makeSeed = (sharedCount, soloCount) => {
    const seed = {
      "accountDeletionRequests/alice": {
        uid: "alice",
        status: DELETION_STATUS.PENDING,
        requestVersion: 1,
        scheduledDeletionAt: new Date(BASE_NOW_MS - 10_000).toISOString(),
        currentStage: "HOSTED_EVENTS",
        stageCursor: null,
        cleanupSummary: { soloEventsDeleted: 0, sharedEventsAnonymized: 0 },
      },
    };
    for (let i = 0; i < sharedCount; i += 1) {
      const id = `ev_shared_${String(i).padStart(2, "0")}`;
      seed[`events/${id}`] = {
        hostId: "alice",
        hostName: "Alice Real",
        hostPhotoUrl: "https://example.com/p.jpg",
        bannerUrl: "https://example.com/b.jpg",
        hasBanner: true,
        status: "ACTIVE",
      };
      seed[`events/${id}/attendees/bob`] = { status: "APPROVED" };
      seed[`eventBanners/${id}`] = { base64: "banner" };
    }
    for (let i = 0; i < soloCount; i += 1) {
      const id = `ev_solo_${String(i).padStart(2, "0")}`;
      seed[`events/${id}`] = { hostId: "alice", hostName: "Alice Real", status: "ACTIVE" };
      seed[`events/${id}/attendees/alice`] = { status: "APPROVED" };
    }
    return seed;
  };

  for (const [sharedCount, soloCount] of [
    [4, 0],
    [10, 0],
    [5, 3],
  ]) {
    const fs = makeDeletionFakeFirestore(makeSeed(sharedCount, soloCount));
    let crashedOnce = false;
    const origAnon = fs.anonymizeSharedEvent.bind(fs);
    fs.anonymizeSharedEvent = async (...args) => {
      if (sharedCount === 10 && !crashedOnce && args[0] === "ev_shared_04") {
        crashedOnce = true;
        const err = new Error("Simulated transient Firestore outage");
        err.errorCode = "UNAVAILABLE";
        throw err;
      }
      return origAnon(...args);
    };

    let now = BASE_NOW_MS;
    for (let run = 0; run < 20; run += 1) {
      await runScheduledAccountDeletion({
        firestore: fs,
        authAdmin: { deleteAuthUser: async () => ({ deleted: true }) },
        env: makeEnv(),
        nowMs: now,
      });
      const req = fs._docs.get("accountDeletionRequests/alice").data;
      if (req.currentStage !== "HOSTED_EVENTS") break;
      now += CONFLICT_BACKOFF_MS + 1000;
    }

    const finalReq = fs._docs.get("accountDeletionRequests/alice").data;
    assert.notEqual(finalReq.currentStage, "HOSTED_EVENTS", `Stuck in HOSTED_EVENTS for ${sharedCount}/${soloCount}`);
    assert.equal(finalReq.cleanupSummary.sharedEventsAnonymized, sharedCount);
    assert.equal(finalReq.cleanupSummary.soloEventsDeleted, soloCount);
    for (let i = 0; i < sharedCount; i += 1) {
      const id = `ev_shared_${String(i).padStart(2, "0")}`;
      assert.equal(fs._docs.get(`events/${id}`).data.hostName, "Deleted member");
      assert.equal(fs._docs.has(`eventBanners/${id}`), false);
    }
    for (let i = 0; i < soloCount; i += 1) {
      const id = `ev_solo_${String(i).padStart(2, "0")}`;
      assert.equal(fs._docs.has(`events/${id}`), false);
    }
  }
});

test("W-6: HOSTED_EVENTS concurrent anonymize conflict does not increment count or skip event and applies backoff", async () => {
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 10_000).toISOString(),
      currentStage: "HOSTED_EVENTS",
      stageCursor: null,
      cleanupSummary: { soloEventsDeleted: 0, sharedEventsAnonymized: 0 },
    },
    "events/ev_01": { hostId: "alice", hostName: "Alice", status: "ACTIVE" },
    "events/ev_01/attendees/bob": { status: "APPROVED" },
    "events/ev_02": { hostId: "alice", hostName: "Alice", status: "ACTIVE" },
    "events/ev_02/attendees/bob": { status: "APPROVED" },
  });

  let conflictOnce = true;
  const origAnon = fs.anonymizeSharedEvent.bind(fs);
  fs.anonymizeSharedEvent = async (eventId, fields, delPaths, updateTime) => {
    if (eventId === "ev_01" && conflictOnce) {
      conflictOnce = false;
      return { updated: false, conflict: true };
    }
    return origAnon(eventId, fields, delPaths, updateTime);
  };

  await runScheduledAccountDeletion({ firestore: fs, env: makeEnv(), nowMs: BASE_NOW_MS });
  const afterConflict = fs._docs.get("accountDeletionRequests/alice").data;
  assert.equal(afterConflict.currentStage, "HOSTED_EVENTS");
  assert.equal(afterConflict.lastErrorCode, "EVENT_ANONYMIZE_CONFLICT");
  assert.equal(afterConflict.cleanupSummary.sharedEventsAnonymized, 0);
  assert.equal(afterConflict.stageCursor, null); // Must NOT skip ev_01
  assert.ok(Date.parse(afterConflict.processingRetryAfter) > BASE_NOW_MS);

  // Immediately retrying before backoff expires skips the job
  const skipped = await runScheduledAccountDeletion({
    firestore: fs,
    env: makeEnv(),
    nowMs: BASE_NOW_MS + 60_000,
  });
  assert.equal(skipped.deletionsDue, 0);

  // After backoff expires, ev_01 and ev_02 both complete cleanly
  await runScheduledAccountDeletion({
    firestore: fs,
    env: makeEnv(),
    nowMs: BASE_NOW_MS + CONFLICT_BACKOFF_MS + 1000,
  });
  const afterRetry = fs._docs.get("accountDeletionRequests/alice").data;
  assert.notEqual(afterRetry.currentStage, "HOSTED_EVENTS");
  assert.equal(afterRetry.cleanupSummary.sharedEventsAnonymized, 2);
  assert.equal(fs._docs.get("events/ev_01").data.hostName, "Deleted member");
  assert.equal(fs._docs.get("events/ev_02").data.hostName, "Deleted member");
});

test("B-2 & W-8: MEETINGS paginates 20 terminal and 30 mixed meetings, handles conflicts, scrubs deleted user names, and advances to FRIENDSHIPS once", async () => {
  const seed = {
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 10_000).toISOString(),
      currentStage: "MEETINGS",
      stageCursor: null,
    },
    "friendships/fr_1": {
      participantUids: ["alice", "bob"],
      requesterId: "alice",
      recipientId: "bob",
      requesterName: "Alice Secret",
      recipientName: "Bob Active",
    },
    "conversations/dm_1": {
      participantUids: ["alice", "bob"],
      title: "Book Club Chat",
    },
    "conversations/dm_1/messages/m_1": {
      senderId: "alice",
      text: "See you at 5pm",
    },
    "reports/rep_1": {
      reporterId: "bob",
      targetId: "alice",
      reason: "Safety log",
    },
  };
  for (let i = 0; i < 20; i += 1) {
    seed[`meetings/mt_term_${String(i).padStart(2, "0")}`] = {
      participantUids: ["alice", "bob"],
      requesterId: "alice",
      hostId: "bob",
      requesterName: "Alice Secret",
      hostName: "Bob Active",
      status: "COMPLETED",
    };
  }
  for (let i = 0; i < 10; i += 1) {
    seed[`meetings/mt_mix_${String(i).padStart(2, "0")}`] = {
      participantUids: ["alice", "bob"],
      requesterId: i % 2 === 0 ? "alice" : "bob",
      hostId: i % 2 === 0 ? "bob" : "alice",
      requesterName: i % 2 === 0 ? "Alice Secret" : "Bob Active",
      hostName: i % 2 === 0 ? "Bob Active" : "Alice Secret",
      status: i % 3 === 0 ? "PENDING" : "ACCEPTED",
    };
  }

  const fs = makeDeletionFakeFirestore(seed);
  let conflictOnce = true;
  const origUpdate = fs.updateMeetingForDeletion.bind(fs);
  fs.updateMeetingForDeletion = async (id, status, updatedAt, updateTime, extra) => {
    if (id === "mt_mix_01" && conflictOnce) {
      conflictOnce = false;
      return { updated: false, conflict: true };
    }
    return origUpdate(id, status, updatedAt, updateTime, extra);
  };

  let now = BASE_NOW_MS;
  for (let run = 0; run < 20; run += 1) {
    await runScheduledAccountDeletion({
      firestore: fs,
      authAdmin: { deleteAuthUser: async () => ({ deleted: true }) },
      env: makeEnv(),
      nowMs: now,
    });
    const req = fs._docs.get("accountDeletionRequests/alice").data;
    if (req.status === DELETION_STATUS.COMPLETED) break;
    now += CONFLICT_BACKOFF_MS + 1000;
  }

  const req = fs._docs.get("accountDeletionRequests/alice").data;
  assert.equal(req.status, DELETION_STATUS.COMPLETED);
  // Terminal meetings preserved with deleted user's name scrubbed and Bob's preserved
  for (let i = 0; i < 20; i += 1) {
    const d = fs._docs.get(`meetings/mt_term_${String(i).padStart(2, "0")}`).data;
    assert.equal(d.status, "COMPLETED");
    assert.equal(d.requesterName, "Deleted member");
    assert.equal(d.hostName, "Bob Active");
  }
  // Mixed requester-PENDING meetings deleted; others transitioned & scrubbed
  assert.equal(fs._docs.has("meetings/mt_mix_00"), false);
  assert.equal(fs._docs.get("meetings/mt_mix_01").data.status, "CANCELLED");
  assert.equal(fs._docs.get("meetings/mt_mix_01").data.hostName, "Deleted member");
  assert.equal(fs._docs.get("meetings/mt_mix_01").data.requesterName, "Bob Active");
  // Friendship preserved with Alice's cached name scrubbed
  assert.equal(fs._docs.get("friendships/fr_1").data.requesterName, "Deleted member");
  assert.equal(fs._docs.get("friendships/fr_1").data.recipientName, "Bob Active");
  // Conversation, message text, custom title, and reports untouched
  assert.equal(fs._docs.get("conversations/dm_1").data.title, "Book Club Chat");
  assert.equal(fs._docs.get("conversations/dm_1/messages/m_1").data.text, "See you at 5pm");
  assert.equal(fs._docs.get("reports/rep_1").data.reason, "Safety log");
});

test("W-1 & EMAIL_DRY_RUN: NOT_CONFIGURED keeps attempts=0 across 8+ runs, delivers once Resend enabled, and EMAIL_DRY_RUN writes DRY_RUN without SENT", async () => {
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS + 12 * 3600_000).toISOString(),
      emailSnapshot: "alice@example.com",
      reminderSentAt: null,
    },
  });

  // 1. ACCOUNT_DELETION_EMAIL_DRY_RUN="true" records DRY_RUN and never marks SENT or reminderSentAt
  const dryMail = await enqueueAndAttemptEmail({
    firestore: fs,
    env: {},
    eventId: "dry_event_1",
    uid: "alice",
    templateKey: EMAIL_TEMPLATES.DELETION_REQUESTED,
    toEmail: "alice@example.com",
    templateData: { scheduledDeletionAt: new Date(BASE_NOW_MS + 7 * DAY_MS).toISOString() },
    nowMs: BASE_NOW_MS,
    emailDryRun: true,
  });
  assert.equal(dryMail.status, "DRY_RUN");
  assert.equal(fs._docs.get("emailOutbox/dry_event_1").data.status, "DRY_RUN");

  // 2. Run 9 times without email config: stays WAITING_FOR_CONFIGURATION with attempts === 0
  let now = BASE_NOW_MS;
  for (let i = 0; i < 9; i += 1) {
    await enqueueAndAttemptEmail({
      firestore: fs,
      env: {},
      eventId: "wait_event_1",
      uid: "alice",
      templateKey: EMAIL_TEMPLATES.DELETION_REQUESTED,
      toEmail: "alice@example.com",
      templateData: { scheduledDeletionAt: new Date(BASE_NOW_MS + 7 * DAY_MS).toISOString() },
      nowMs: now,
      emailDryRun: false,
      attemptSend: true,
    });
    const row = fs._docs.get("emailOutbox/wait_event_1").data;
    assert.equal(row.status, "WAITING_FOR_CONFIGURATION");
    assert.equal(row.attempts, 0);
    now += 24 * 3600_000 + 1000;
  }

  // 3. Configure Resend later -> scheduler drains WAITING_FOR_CONFIGURATION exactly once
  const configuredEnv = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
    ACCOUNT_DELETION_PROCESSING_ENABLED: "false",
  });
  assert.equal(inspectEmailReadiness(configuredEnv).configured, true);
  assert.equal(
    inspectEmailReadiness(
      makeEnv({
        EMAIL_PROVIDER: "resend",
        EMAIL_API_KEY: "test_only_not_real",
        EMAIL_FROM_ADDRESS: "not-an-email",
      })
    ).reason,
    "EMAIL_FROM_ADDRESS_INVALID"
  );

  let sentCount = 0;
  const fetchFn = async () => {
    sentCount += 1;
    return new Response(JSON.stringify({ id: "resend_ok" }), { status: 200 });
  };

  await runScheduledAccountDeletion({ firestore: fs, env: configuredEnv, nowMs: now, fetchFn });
  assert.equal(fs._docs.get("emailOutbox/wait_event_1").data.status, "SENT");
  const sentAfterFirst = sentCount;
  assert.ok(sentAfterFirst >= 1);

  // Repeat run does NOT duplicate sent emails
  await runScheduledAccountDeletion({ firestore: fs, env: configuredEnv, nowMs: now + 3600_000, fetchFn });
  assert.equal(sentCount, sentAfterFirst);

  // 4. requestAccountDeletion rejects with 503 when !emailDryRun && !emailCfg.configured
  await assert.rejects(
    () =>
      requestAccountDeletion({
        authUid: "bob",
        authTime: Math.floor(BASE_NOW_MS / 1000),
        body: {},
        nowMs: BASE_NOW_MS,
        firestore: fs,
        authAdmin: { lookupAuthUser: async () => ({ uid: "bob", email: "bob@example.com" }) },
        env: makeEnv({ ACCOUNT_DELETION_EMAIL_DRY_RUN: "false" }), // missing EMAIL_*
      }),
    (err) => err && err.status === 503 && err.errorCode === "EMAIL_PROVIDER_UNSET"
  );
  assert.equal(fs._docs.has("accountDeletionRequests/bob"), false);
});

test("W-4: resolveAuthoritativeEmail fails closed without silent fallback to ID token email", async () => {
  await assert.rejects(
    () => resolveAuthoritativeEmail({ authAdmin: null, authUid: "alice" }),
    (err) => err && err.status === 503 && err.errorCode === "AUTH_ADMIN_NOT_CONFIGURED"
  );

  await assert.rejects(
    () =>
      resolveAuthoritativeEmail({
        authAdmin: {
          lookupAuthUser: async () => {
            const e = new Error("Forbidden");
            e.status = 403;
            e.errorCode = "PERMISSION_DENIED";
            throw e;
          },
        },
        authUid: "alice",
      }),
    (err) => err && err.errorCode === "PERMISSION_DENIED"
  );

  await assert.rejects(
    () =>
      resolveAuthoritativeEmail({
        authAdmin: {
          lookupAuthUser: async () => {
            const e = new Error("Unavailable");
            e.status = 503;
            e.errorCode = "INTERNAL_ERROR";
            throw e;
          },
        },
        authUid: "alice",
      }),
    (err) => err && err.status === 503
  );

  await assert.rejects(
    () =>
      resolveAuthoritativeEmail({
        authAdmin: { lookupAuthUser: async () => ({ uid: "alice", email: "" }) },
        authUid: "alice",
      }),
    (err) => err && err.status === 422 && err.errorCode === "AUTHORITATIVE_EMAIL_UNAVAILABLE"
  );

  const ok = await resolveAuthoritativeEmail({
    authAdmin: { lookupAuthUser: async () => ({ uid: "alice", email: "alice@example.com" }) },
    authUid: "alice",
  });
  assert.equal(ok, "alice@example.com");
});

test("W-7: 6 overdue PENDING accounts do not starve accounts entering the 24-hour reminder window and pagination completes", async () => {
  const seed = {};
  for (let i = 0; i < 6; i += 1) {
    seed[`accountDeletionRequests/overdue_${i}`] = {
      uid: `overdue_${i}`,
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS - (i + 1) * 3600_000).toISOString(),
      emailSnapshot: `overdue${i}@example.com`,
      reminderSentAt: null,
    };
  }
  // 7 accounts inside the upcoming 24h window (>1 page of 5)
  for (let i = 0; i < 7; i += 1) {
    seed[`accountDeletionRequests/soon_${i}`] = {
      uid: `soon_${i}`,
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS + (i + 1) * 3600_000).toISOString(),
      emailSnapshot: `soon${i}@example.com`,
      reminderSentAt: null,
    };
  }

  const fs = makeDeletionFakeFirestore(seed);
  const sentTo = [];
  const fetchFn = async (_url, init) => {
    sentTo.push(JSON.parse(init.body).to[0]);
    return new Response(JSON.stringify({ id: "rem_ok" }), { status: 200 });
  };
  const env = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
    ACCOUNT_DELETION_PROCESSING_ENABLED: "false",
  });

  // Unconfigured run keeps reminderSentAt null
  await runScheduledAccountDeletion({
    firestore: fs,
    env: makeEnv({ ACCOUNT_DELETION_PROCESSING_ENABLED: "false" }),
    nowMs: BASE_NOW_MS,
  });
  assert.equal(fs._docs.get("accountDeletionRequests/soon_0").data.reminderSentAt, null);

  // Configured runs send reminders to ALL 7 upcoming accounts without overdue accounts starving them
  await runScheduledAccountDeletion({ firestore: fs, env, nowMs: BASE_NOW_MS + 1000, fetchFn });
  await runScheduledAccountDeletion({ firestore: fs, env, nowMs: BASE_NOW_MS + 2000, fetchFn });
  for (let i = 0; i < 7; i += 1) {
    assert.ok(fs._docs.get(`accountDeletionRequests/soon_${i}`).data.reminderSentAt);
    assert.ok(sentTo.includes(`soon${i}@example.com`));
  }
  for (let i = 0; i < 6; i += 1) {
    assert.equal(sentTo.includes(`overdue${i}@example.com`), false);
  }
  // Repeat run does NOT re-send
  const beforeRepeat = sentTo.length;
  await runScheduledAccountDeletion({ firestore: fs, env, nowMs: BASE_NOW_MS + 3600_000, fetchFn });
  assert.equal(sentTo.length, beforeRepeat);
});

test("W-11: assertRecentAuth rejects missing, string, invalid, future, or stale auth_time and accepts valid numeric recent auth_time", () => {
  const nowSec = Math.floor(BASE_NOW_MS / 1000);
  for (const bad of [null, undefined, String(nowSec), NaN, 0, -5, nowSec + 120, nowSec - 901]) {
    assert.throws(
      () => assertRecentAuth(bad, nowSec),
      (err) => err && err.status === 403 && err.errorCode === "RECENT_LOGIN_REQUIRED"
    );
  }
  assert.doesNotThrow(() => assertRecentAuth(nowSec - 30, nowSec));
  assert.doesNotThrow(() => assertRecentAuth(nowSec + 10, nowSec));
});

test("W-5: finalization respects reserved subrequest margin and does not exceed Workers Free limit", async () => {
  const fs = makeDeletionFakeFirestore({
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 10_000).toISOString(),
      currentStage: "USER_SINGLETONS",
      emailSnapshot: "alice@example.com",
    },
    "users/alice": { displayName: "Alice" },
  });
  const env = makeEnv({
    EMAIL_PROVIDER: "resend",
    EMAIL_API_KEY: "test_only_not_real",
    EMAIL_FROM_ADDRESS: "AirMate <noreply@example.com>",
  });
  const report = await runScheduledAccountDeletion({
    firestore: fs,
    authAdmin: { deleteAuthUser: async () => ({ deleted: true }) },
    env,
    nowMs: BASE_NOW_MS,
    fetchFn: async () => new Response(JSON.stringify({ id: "done_1" }), { status: 200 }),
  });
  assert.equal(report.deletionsCompleted, 1);
  assert.ok(report.subrequestsUsed <= 40, `Expected <= 40 subrequests, got ${report.subrequestsUsed}`);
});

test("Cursor REST verification: listEventsByHost, listMeetingsForParticipant, and listFriendshipsForParticipant emit orderBy __name__ ASC and exclusive startAt (before:false) with full referenceValue", async () => {
  const captured = [];
  const rest = new FirestoreRestClient({
    projectId: PROJECT_ID,
    databaseId: "(default)",
    accessToken: "fake_oauth",
    fetchFn: async (url, init) => {
      captured.push({ url: String(url), body: JSON.parse(init.body) });
      return new Response("[]", { status: 200 });
    },
  });

  await rest.listEventsByHost("alice", 3, null);
  await rest.listEventsByHost("alice", 3, "ev_shared_02");
  await rest.listMeetingsForParticipant("alice", 15, null);
  await rest.listMeetingsForParticipant("alice", 15, "mt_term_14");
  await rest.listFriendshipsForParticipant("alice", 15, "fr_09");

  assert.equal(captured[0].body.structuredQuery.startAt, undefined);
  assert.deepEqual(captured[0].body.structuredQuery.orderBy, [
    { field: { fieldPath: "__name__" }, direction: "ASCENDING" },
  ]);

  assert.deepEqual(captured[1].body.structuredQuery.orderBy, [
    { field: { fieldPath: "__name__" }, direction: "ASCENDING" },
  ]);
  assert.deepEqual(captured[1].body.structuredQuery.startAt, {
    before: false,
    values: [
      {
        referenceValue: `projects/${PROJECT_ID}/databases/(default)/documents/events/ev_shared_02`,
      },
    ],
  });

  assert.equal(captured[2].body.structuredQuery.startAt, undefined);
  assert.deepEqual(captured[2].body.structuredQuery.orderBy, [
    { field: { fieldPath: "__name__" }, direction: "ASCENDING" },
  ]);

  assert.deepEqual(captured[3].body.structuredQuery.orderBy, [
    { field: { fieldPath: "__name__" }, direction: "ASCENDING" },
  ]);
  assert.deepEqual(captured[3].body.structuredQuery.startAt, {
    before: false,
    values: [
      {
        referenceValue: `projects/${PROJECT_ID}/databases/(default)/documents/meetings/mt_term_14`,
      },
    ],
  });

  assert.deepEqual(captured[4].body.structuredQuery.startAt, {
    before: false,
    values: [
      {
        referenceValue: `projects/${PROJECT_ID}/databases/(default)/documents/friendships/fr_09`,
      },
    ],
  });

  // Verify no document is repeated across pages and stageCursor resets to null on stage advance
  const seed = {
    "accountDeletionRequests/alice": {
      uid: "alice",
      status: DELETION_STATUS.PENDING,
      requestVersion: 1,
      scheduledDeletionAt: new Date(BASE_NOW_MS - 10_000).toISOString(),
      currentStage: "HOSTED_EVENTS",
      stageCursor: null,
      cleanupSummary: { soloEventsDeleted: 0, sharedEventsAnonymized: 0 },
    },
  };
  for (let i = 0; i < 4; i += 1) {
    const id = `ev_shared_${String(i).padStart(2, "0")}`;
    seed[`events/${id}`] = { hostId: "alice", hostName: "Alice", status: "ACTIVE" };
    seed[`events/${id}/attendees/bob`] = { status: "APPROVED" };
  }
  const fakeFs = makeDeletionFakeFirestore(seed);
  const seenEventIds = [];
  const origAnon = fakeFs.anonymizeSharedEvent.bind(fakeFs);
  fakeFs.anonymizeSharedEvent = async (eventId, ...restArgs) => {
    seenEventIds.push(eventId);
    return origAnon(eventId, ...restArgs);
  };

  // Run 1 processes page 1 (ev_shared_00..02) and persists stageCursor = "ev_shared_02"
  await runScheduledAccountDeletion({
    firestore: fakeFs,
    authAdmin: { deleteAuthUser: async () => ({ deleted: true }) },
    env: makeEnv(),
    nowMs: BASE_NOW_MS,
  });
  const reqMid = fakeFs._docs.get("accountDeletionRequests/alice").data;
  assert.deepEqual(seenEventIds, ["ev_shared_00", "ev_shared_01", "ev_shared_02"]);
  assert.equal(reqMid.currentStage, "HOSTED_EVENTS");
  assert.equal(reqMid.stageCursor, "ev_shared_02");

  // Run 2 resumes strictly AFTER "ev_shared_02", processes ev_shared_03 once, and resets stageCursor = null
  await runScheduledAccountDeletion({
    firestore: fakeFs,
    authAdmin: { deleteAuthUser: async () => ({ deleted: true }) },
    env: makeEnv(),
    nowMs: BASE_NOW_MS + 1000,
  });
  const reqAfter = fakeFs._docs.get("accountDeletionRequests/alice").data;
  assert.deepEqual(seenEventIds, ["ev_shared_00", "ev_shared_01", "ev_shared_02", "ev_shared_03"]);
  assert.equal(new Set(seenEventIds).size, 4);
  assert.notEqual(reqAfter.currentStage, "HOSTED_EVENTS");
  assert.equal(reqAfter.stageCursor, null);
});
