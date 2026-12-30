"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");

const { resolveConfig } = require("./config");
const { createApiHandler } = require("./httpApi");
const { deliverNotification, deterministicDedupeKey } = require("./notificationCore");
const {
  CLEANUP_STAGES,
  DELETED_MEMBER_NAME,
  assertAllowedDeletePath,
} = require("./accountDeletionStages");
const {
  DAY_MS,
  CONFLICT_BACKOFF_MS,
  PROCESSING_LEASE_MS,
  requestAccountDeletion,
  cancelAccountDeletion,
  claimDeletionRequestForProcessing,
  processDeletionTask,
  reconcileAccountDeletions,
} = require("./accountDeletion");
const { runCancelledEventCleanup } = require("./cancelledEventCleanup");

const DELETE_SENTINEL = Symbol("DELETE_FIELD");
const DOC_ID_FIELD = "__name__";

function cloneVal(v) {
  if (v instanceof Date) return new Date(v.getTime());
  if (Array.isArray(v)) return v.map(cloneVal);
  if (v && typeof v === "object" && v !== DELETE_SENTINEL) {
    const out = {};
    for (const [k, val] of Object.entries(v)) out[k] = cloneVal(val);
    return out;
  }
  return v;
}

function toComparable(v) {
  if (v instanceof Date) return v.getTime();
  if (v && typeof v === "object" && typeof v.toMillis === "function") return v.toMillis();
  return v;
}

/**
 * Full-featured in-memory Firestore Admin SDK test double supporting:
 *   - Nested collections & collectionGroup queries
 *   - where (==, <=, >=, array-contains), orderBy (__name__ / fields), startAfter(docRef|snap), limit
 *   - Transactions with updateTime version tracking & optional hook for conflict injection
 *   - Batches & FieldValue.delete() sentinel
 */
function createAdminFakeDb(seed = {}) {
  const store = new Map();
  const versions = new Map();
  let versionSeq = 1;

  function bumpVersion(path) {
    versionSeq += 1;
    versions.set(path, `v${versionSeq}`);
  }

  for (const [path, data] of Object.entries(seed)) {
    store.set(path, cloneVal(data));
    bumpVersion(path);
  }

  function applyPatch(existing, patch) {
    const next = existing ? cloneVal(existing) : {};
    for (const [k, v] of Object.entries(patch || {})) {
      if (v === DELETE_SENTINEL) {
        delete next[k];
      } else {
        next[k] = cloneVal(v);
      }
    }
    return next;
  }

  function makeSnap(path) {
    const exists = store.has(path);
    const raw = exists ? cloneVal(store.get(path)) : undefined;
    const ref = makeDocRef(path);
    return {
      id: path.split("/").pop(),
      ref,
      exists,
      updateTime: exists ? versions.get(path) : undefined,
      data: () => (exists ? cloneVal(raw) : undefined),
    };
  }

  function makeDocRef(path) {
    return {
      path,
      id: path.split("/").pop(),
      async get() {
        return makeSnap(path);
      },
      async set(data, options) {
        const next = options && options.merge && store.has(path) ? applyPatch(store.get(path), data) : applyPatch(null, data);
        store.set(path, next);
        bumpVersion(path);
      },
      async update(patch) {
        if (!store.has(path)) {
          const err = new Error(`NOT_FOUND: ${path}`);
          err.code = 5;
          throw err;
        }
        store.set(path, applyPatch(store.get(path), patch));
        bumpVersion(path);
      },
      async delete() {
        store.delete(path);
        versions.delete(path);
      },
      collection(name) {
        return makeQuery(`${path}/${name}`, false);
      },
    };
  }

  function makeQuery(prefix, isGroup, filters = [], orders = [], afterVal = null, limitCount = null) {
    return {
      doc(id) {
        if (isGroup) throw new Error("doc() invalid on collectionGroup");
        return makeDocRef(`${prefix}/${id}`);
      },
      where(field, op, value) {
        return makeQuery(prefix, isGroup, [...filters, { field, op, value }], orders, afterVal, limitCount);
      },
      orderBy(field, dir = "asc") {
        return makeQuery(prefix, isGroup, filters, [...orders, { field, dir }], afterVal, limitCount);
      },
      startAfter(cursor) {
        return makeQuery(prefix, isGroup, filters, orders, cursor, limitCount);
      },
      limit(n) {
        return makeQuery(prefix, isGroup, filters, orders, afterVal, n);
      },
      async get() {
        const matched = [];
        for (const path of store.keys()) {
          if (isGroup) {
            const parts = path.split("/");
            if (parts.length < 2 || parts[parts.length - 2] !== prefix) continue;
          } else {
            const pfx = `${prefix}/`;
            if (!path.startsWith(pfx)) continue;
            const rem = path.slice(pfx.length);
            if (rem.includes("/")) continue;
          }
          const data = store.get(path);
          let ok = true;
          for (const f of filters) {
            const v = data[f.field];
            if (f.op === "==") {
              if (v !== f.value) ok = false;
            } else if (f.op === "array-contains") {
              if (!Array.isArray(v) || !v.includes(f.value)) ok = false;
            } else if (f.op === "<=") {
              if (v === undefined || v === null || toComparable(v) > toComparable(f.value)) ok = false;
            } else if (f.op === ">=") {
              if (v === undefined || v === null || toComparable(v) < toComparable(f.value)) ok = false;
            } else {
              throw new Error(`Unsupported op: ${f.op}`);
            }
            if (!ok) break;
          }
          if (ok) matched.push(makeSnap(path));
        }

        if (orders.length > 0) {
          matched.sort((a, b) => {
            for (const o of orders) {
              const av = o.field === DOC_ID_FIELD ? a.id : toComparable(a.data()[o.field]);
              const bv = o.field === DOC_ID_FIELD ? b.id : toComparable(b.data()[o.field]);
              if (av === bv) continue;
              if (av === undefined || av === null) return o.dir === "desc" ? 1 : -1;
              if (bv === undefined || bv === null) return o.dir === "desc" ? -1 : 1;
              const cmp = av < bv ? -1 : 1;
              return o.dir === "desc" ? -cmp : cmp;
            }
            return 0;
          });
        } else {
          matched.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
        }

        let sliced = matched;
        if (afterVal !== null && afterVal !== undefined) {
          const cursorId = typeof afterVal === "string" ? afterVal : afterVal.id;
          const idx = sliced.findIndex((s) => s.id === cursorId);
          if (idx >= 0) sliced = sliced.slice(idx + 1);
        }
        if (typeof limitCount === "number") {
          sliced = sliced.slice(0, limitCount);
        }
        return { docs: sliced, empty: sliced.length === 0 };
      },
    };
  }

  let onBeforeTxGet = null;
  const db = {
    _store: store,
    _versions: versions,
    setOnBeforeTxGet(fn) {
      onBeforeTxGet = fn;
    },
    doc(path) {
      return makeDocRef(path);
    },
    collection(name) {
      return makeQuery(name, false);
    },
    collectionGroup(name) {
      return makeQuery(name, true);
    },
    batch() {
      const ops = [];
      return {
        delete(ref) {
          ops.push(() => {
            store.delete(ref.path);
            versions.delete(ref.path);
          });
        },
        set(ref, data, options) {
          ops.push(() => {
            const next = options && options.merge && store.has(ref.path) ? applyPatch(store.get(ref.path), data) : applyPatch(null, data);
            store.set(ref.path, next);
            bumpVersion(ref.path);
          });
        },
        async commit() {
          for (const op of ops) op();
        },
      };
    },
    async runTransaction(fn) {
      const txOps = [];
      const tx = {
        async get(ref) {
          if (onBeforeTxGet) onBeforeTxGet(ref.path);
          return makeSnap(ref.path);
        },
        set(ref, data, options) {
          txOps.push(() => {
            const next = options && options.merge && store.has(ref.path) ? applyPatch(store.get(ref.path), data) : applyPatch(null, data);
            store.set(ref.path, next);
            bumpVersion(ref.path);
          });
        },
        update(ref, patch) {
          txOps.push(() => {
            if (!store.has(ref.path)) throw new Error(`NOT_FOUND: ${ref.path}`);
            store.set(ref.path, applyPatch(store.get(ref.path), patch));
            bumpVersion(ref.path);
          });
        },
        delete(ref) {
          txOps.push(() => {
            store.delete(ref.path);
            versions.delete(ref.path);
          });
        },
      };
      const out = await fn(tx);
      for (const op of txOps) op();
      return out;
    },
  };
  return db;
}

function createFakeAuth(users = {}, tokenMap = {}) {
  const deleted = [];
  return {
    deleted,
    async verifyIdToken(token) {
      const entry = tokenMap[token];
      if (!entry) {
        const err = new Error("Invalid token");
        err.code = "auth/id-token-expired";
        throw err;
      }
      if (entry.revoked) {
        const err = new Error("Token revoked");
        err.code = "auth/id-token-revoked";
        throw err;
      }
      return entry;
    },
    async getUser(uid) {
      const u = users[uid];
      if (!u) {
        const err = new Error("User not found");
        err.code = "auth/user-not-found";
        throw err;
      }
      return { uid, ...u };
    },
    async deleteUser(uid) {
      if (!users[uid]) {
        const err = new Error("User not found");
        err.code = "auth/user-not-found";
        throw err;
      }
      deleted.push(uid);
      delete users[uid];
    },
  };
}

function createFakeMessaging() {
  const calls = [];
  return {
    calls,
    async sendEachForMulticast(payload) {
      calls.push(payload);
      return {
        successCount: payload.tokens.length,
        failureCount: 0,
        responses: payload.tokens.map(() => ({ success: true })),
      };
    },
  };
}

function createFakeTaskScheduler() {
  const tasks = [];
  const seen = new Set();
  return {
    tasks,
    async scheduleDeletion(payload) {
      if (seen.has(payload.taskId)) {
        const err = new Error("Task already exists");
        err.code = "functions/task-already-exists";
        throw err;
      }
      seen.add(payload.taskId);
      tasks.push(payload);
      return { scheduled: true, taskId: payload.taskId };
    },
  };
}

function invokeHttp(handler, { method = "GET", path = "/health", headers = {}, body = undefined }) {
  return new Promise((resolve) => {
    const req = {
      method,
      path,
      url: path,
      headers,
      body,
      rawBody:
        body === undefined
          ? undefined
          : typeof body === "string"
          ? Buffer.from(body, "utf8")
          : Buffer.from(JSON.stringify(body), "utf8"),
    };
    const outHeaders = {};
    let statusCode = 200;
    const res = {
      status(code) {
        statusCode = code;
        return res;
      },
      set(k, v) {
        outHeaders[k.toLowerCase()] = v;
        return res;
      },
      setHeader(k, v) {
        outHeaders[k.toLowerCase()] = v;
      },
      send(chunk) {
        resolve({ status: statusCode, headers: outHeaders, json: JSON.parse(String(chunk)) });
      },
      end(chunk) {
        resolve({ status: statusCode, headers: outHeaders, json: chunk ? JSON.parse(String(chunk)) : null });
      },
    };
    handler(req, res);
  });
}

test("config defaults keep deletion, cleanup, and email strictly disabled/dry-run", () => {
  const cfg = resolveConfig({});
  assert.equal(cfg.accountDeletionGraceEnabled, false);
  assert.equal(cfg.accountDeletionProcessingEnabled, false);
  assert.equal(cfg.accountDeletionDryRun, true);
  assert.equal(cfg.accountDeletionGraceDays, 7);
  assert.equal(cfg.emailEnabled, false);
  assert.equal(cfg.emailStatus, "EMAIL_DISABLED");
  assert.equal(cfg.cancelledEventCleanupEnabled, false);
  assert.equal(cfg.cleanupDryRun, true);
  assert.equal(cfg.cancelledEventRetentionDays, 30);
});

test("HTTP API preserves Worker route compatibility, retired 410, validation, and auth checks", async () => {
  const nowMs = Date.UTC(2026, 11, 30, 12, 0, 0);
  const nowSec = Math.floor(nowMs / 1000);
  const tokenAlice = "tok_alice_valid_token_123456";
  const tokenStale = "tok_alice_stale_auth_123456";
  const tokenNoAuthTime = "tok_alice_no_auth_time_123456";
  const tokenRevoked = "tok_alice_revoked_1234567890";

  const db = createAdminFakeDb({
    "users/alice/fcmTokens/d1": { token: "fcm_token_alice_device_0001" },
    "publicProfiles/alice": { displayName: "Alice" },
    "conversations/conv1": { participantUids: ["alice", "bob"] },
    "conversations/conv1/messages/m1": { senderId: "alice", text: "secret DM" },
    "users/bob/fcmTokens/d1": { token: "fcm_token_bob_device_0001" },
    "reports/rep1": { reporterId: "alice", targetType: "USER" },
  });
  const auth = createFakeAuth(
    { alice: { email: "alice@example.com" } },
    {
      [tokenAlice]: { uid: "alice", auth_time: nowSec - 60, iat: nowSec - 10 },
      [tokenStale]: { uid: "alice", auth_time: nowSec - 1200, iat: nowSec - 10 },
      [tokenNoAuthTime]: { uid: "alice", iat: nowSec - 10 }, // no auth_time -> must NOT fallback to iat
      [tokenRevoked]: { uid: "alice", revoked: true },
    }
  );
  const messaging = createFakeMessaging();
  const taskScheduler = createFakeTaskScheduler();

  const handler = createApiHandler({
    db,
    auth,
    messaging,
    taskScheduler,
    getEnv: () => ({
      ACCOUNT_DELETION_GRACE_ENABLED: "true",
      ACCOUNT_DELETION_PROCESSING_ENABLED: "false",
      ACCOUNT_DELETION_DRY_RUN: "true",
    }),
    nowProvider: () => new Date(nowMs),
    nowMsProvider: () => nowMs,
    log: () => {},
  });

  // 1. Health check
  const health = await invokeHttp(handler, { method: "GET", path: "/health" });
  assert.equal(health.status, 200);
  assert.equal(health.json.ok, true);
  assert.equal(health.json.emailStatus, "EMAIL_DISABLED");
  assert.equal(health.json.graceDeletionEnabled, true);
  assert.equal(health.json.deletionDryRun, true);

  // 2. Retired immediate deletion route
  const retired = await invokeHttp(handler, { method: "POST", path: "/v1/account/cleanup" });
  assert.equal(retired.status, 410);
  assert.equal(retired.json.errorCode, "GRACE_PERIOD_REQUIRED");

  // 3. Unknown route / method / content-type / missing auth / revoked token
  assert.equal((await invokeHttp(handler, { method: "GET", path: "/nope" })).status, 404);
  assert.equal((await invokeHttp(handler, { method: "POST", path: "/health" })).status, 405);
  assert.equal(
    (await invokeHttp(handler, {
      method: "POST",
      path: "/v1/account/deletion/request",
      headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "text/plain" },
      body: "{}",
    })).status,
    415
  );
  assert.equal(
    (await invokeHttp(handler, {
      method: "POST",
      path: "/v1/account/deletion/request",
      headers: { "Content-Type": "application/json" },
      body: {},
    })).status,
    401
  );
  const revRes = await invokeHttp(handler, {
    method: "GET",
    path: "/v1/account/deletion/status",
    headers: { Authorization: `Bearer ${tokenRevoked}` },
  });
  assert.equal(revRes.status, 401);
  assert.equal(revRes.json.errorCode, "TOKEN_REVOKED");

  // 4. Rejects oversized body (413) and unexpected request body keys (400)
  assert.equal(
    (await invokeHttp(handler, {
      method: "POST",
      path: "/v1/notifications/dispatch",
      headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
      body: JSON.stringify({ pad: "x".repeat(4200) }),
    })).status,
    413
  );
  assert.equal(
    (await invokeHttp(handler, {
      method: "POST",
      path: "/v1/account/deletion/request",
      headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
      body: { graceDays: 1 },
    })).status,
    400
  );

  // 5. Rejects stale auth_time and missing auth_time (no iat fallback)
  for (const badTok of [tokenStale, tokenNoAuthTime]) {
    const r = await invokeHttp(handler, {
      method: "POST",
      path: "/v1/account/deletion/request",
      headers: { Authorization: `Bearer ${badTok}`, "Content-Type": "application/json" },
      body: {},
    });
    assert.equal(r.status, 403);
    assert.equal(r.json.errorCode, "RECENT_LOGIN_REQUIRED");
  }

  // 6. Dispatch CHAT_MESSAGE uses privacy-safe body and rejects forbidden keys
  const badDispatch = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/notifications/dispatch",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: { eventType: "CHAT_MESSAGE", sourceIds: { conversationId: "conv1", messageId: "m1" }, title: "Spoof" },
  });
  assert.equal(badDispatch.status, 400);
  assert.equal(badDispatch.json.errorCode, "FORBIDDEN_FIELD");

  const okDispatch = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/notifications/dispatch",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: { eventType: "CHAT_MESSAGE", sourceIds: { conversationId: "conv1", messageId: "m1" } },
  });
  assert.equal(okDispatch.status, 200);
  assert.equal(okDispatch.json.dispatched, 1);
  assert.equal(messaging.calls.length, 1);
  assert.equal(messaging.calls[0].notification.body, "Sent you a message");

  // 7. Self-test push deduplicates within same minute
  const test1 = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/notifications/test",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: {},
  });
  const test2 = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/notifications/test",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: {},
  });
  assert.equal(test1.json.status, "SENT");
  assert.equal(test2.json.alreadySentRecently, true);

  // 8. Account deletion request -> status -> idempotent repeat -> cancel (EMAIL_DISABLED throughout)
  const req1 = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/account/deletion/request",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: {},
  });
  assert.equal(req1.status, 200);
  assert.equal(req1.json.status, "PENDING");
  assert.equal(req1.json.emailStatus, "EMAIL_DISABLED");
  assert.equal(req1.json.taskScheduled, true);
  assert.equal(req1.json.emailSnapshot, undefined);
  assert.equal(taskScheduler.tasks.length, 1);

  const req2 = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/account/deletion/request",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: {},
  });
  assert.equal(req2.json.alreadyPending, true);
  assert.equal(req2.json.scheduledDeletionAt, req1.json.scheduledDeletionAt);
  assert.equal(taskScheduler.tasks.length, 1); // deduplicated task ID

  const statusRes = await invokeHttp(handler, {
    method: "GET",
    path: "/v1/account/deletion/status",
    headers: { Authorization: `Bearer ${tokenAlice}` },
  });
  assert.equal(statusRes.json.status, "PENDING");
  assert.equal(statusRes.json.canRestore, true);
  assert.equal(statusRes.json.emailStatus, "EMAIL_DISABLED");

  const cancelRes = await invokeHttp(handler, {
    method: "POST",
    path: "/v1/account/deletion/cancel",
    headers: { Authorization: `Bearer ${tokenAlice}`, "Content-Type": "application/json" },
    body: {},
  });
  assert.equal(cancelRes.status, 200);
  assert.equal(cancelRes.json.status, "RESTORED");
  assert.equal(cancelRes.json.emailStatus, "EMAIL_DISABLED");
  assert.ok(db._store.has("users/alice/fcmTokens/d1"));
});

test("notificationCore suppresses non-safety pushes during PENDING/PROCESSING without deleting tokens", async () => {
  const nowMs = Date.UTC(2026, 11, 30, 12, 0, 0);
  const db = createAdminFakeDb({
    "accountDeletionRequests/bob": { status: "PENDING" },
    "users/bob/fcmTokens/t1": { token: "fcm_bob_keep_alive_12345" },
    "notificationDeliveryLogs/stale_key": {
      status: "IN_FLIGHT",
      attempts: 1,
      updatedAt: new Date(nowMs - 10 * 60 * 1000),
    },
  });
  const messaging = createFakeMessaging();

  const suppressed = await deliverNotification({
    db,
    messaging,
    nowProvider: () => new Date(nowMs),
    nowMsProvider: () => nowMs,
    event: {
      recipientId: "bob",
      actorId: "alice",
      type: "MESSAGE",
      category: "CHAT_MESSAGE",
      title: "Alice",
      body: "Hi",
      targetType: "CONVERSATION",
      targetId: "c1",
    },
  });
  assert.equal(suppressed.status, "SKIPPED_PENDING_DELETION");
  assert.equal(messaging.calls.length, 0);
  assert.ok(db._store.has("users/bob/fcmTokens/t1")); // token preserved for recovery

  const safety = await deliverNotification({
    db,
    messaging,
    nowProvider: () => new Date(nowMs),
    nowMsProvider: () => nowMs,
    event: {
      recipientId: "bob",
      actorId: null,
      type: "SAFETY",
      category: "SAFETY_UPDATE",
      title: "Safety report received",
      body: "Received",
      targetType: "SETTINGS",
      targetId: "rep1",
    },
  });
  assert.equal(safety.status, "SENT");
  assert.equal(messaging.calls.length, 1);

  // Stale IN_FLIGHT (> 5 min) recovers cleanly
  const recovered = await deliverNotification({
    db,
    messaging,
    nowProvider: () => new Date(nowMs),
    nowMsProvider: () => nowMs,
    event: {
      recipientId: "carol",
      actorId: "alice",
      type: "FEED",
      category: "POST_LIKE",
      title: "Like",
      body: "Alice liked your post",
      dedupeKey: "stale_key",
    },
  });
  assert.equal(recovered.status, "NO_TOKENS");
  assert.equal(db._store.get("notificationDeliveryLogs/stale_key").attempts, 2);
});

test("all 14 cleanup stages complete cleanly with cursor pagination, name scrubbing, conflict backoff, protected collections, and AUTH_USER last", async () => {
  const nowMs = Date.UTC(2027, 0, 10, 12, 0, 0);
  const uid = "uid_del_1";
  const seed = {
    "accountDeletionRequests/uid_del_1": {
      uid,
      status: "PENDING",
      requestVersion: 1,
      graceDays: 7,
      requestedAt: new Date(nowMs - 8 * DAY_MS),
      scheduledDeletionAt: new Date(nowMs - DAY_MS),
      currentStage: CLEANUP_STAGES[0],
      stageCursor: null,
      stepSeq: 0,
      cleanupSummary: {},
    },
    "eventInvitations/inv1": { inviteeId: uid, hostId: "other" },
    "eventInvitations/inv2": { hostId: uid, inviteeId: "other" },
    "events/ev_other/comments/c1": { authorId: uid, text: "hi" },
    "posts/p_other": { authorId: "other", likesCount: 1 },
    [`posts/p_other/likes/${uid}`]: { userId: uid },
    "posts/p_own": { authorId: uid },
    "posts/p_own/likes/other": { userId: "other" },
    "activities/act1": { creatorId: uid },
    "eventMemories/mem1": { authorId: uid },
    // Protected records (MUST NEVER be deleted)
    "conversations/conv_shared": { participantUids: [uid, "other"] },
    "conversations/conv_shared/messages/msg1": { senderId: uid, text: "kept" },
    "reports/rep_kept": { reporterId: uid },
    "notificationDeliveryLogs/log_kept": { recipientId: uid, status: "SENT" },
    // Friendships (preserved + name scrubbed)
    "friendships/fr_1": {
      participantUids: [uid, "friend_a"],
      requesterId: uid,
      requesterName: "Alice RealName",
      recipientId: "friend_a",
      recipientName: "Bob",
      status: "VERIFIED",
    },
    // User private data & singletons
    "notifications/n1": { userId: uid },
    [`users/${uid}/fcmTokens/t1`]: { token: "tok_1234567890" },
    [`users/${uid}`]: { displayName: "Alice" },
    [`publicProfiles/${uid}`]: { displayName: "Alice" },
    [`userAvailability/${uid}`]: { available: true },
    [`profileImages/${uid}`]: { data: "img" },
    "usernames/alice_handle": { userId: uid },
  };

  // 4 shared hosted events + 1 solo hosted event (tests cursor pagination across multiple pages)
  for (let i = 1; i <= 4; i += 1) {
    seed[`events/ev_shared_0${i}`] = {
      hostId: uid,
      hostName: "Alice RealName",
      hostPhotoUrl: "https://example.com/p.jpg",
      status: i === 4 ? "COMPLETED" : "ACTIVE",
      attendeeCount: 2,
      ...(i === 4 ? { cancelledAt: new Date(nowMs - DAY_MS) } : {}),
    };
    seed[`events/ev_shared_0${i}/attendees/friend_a`] = { status: "APPROVED" };
    seed[`eventBanners/ev_shared_0${i}`] = { bytes: "abc" };
  }
  seed["events/ev_solo_05"] = { hostId: uid, status: "ACTIVE", attendeeCount: 1 };

  // 20 meetings (mixed PENDING/ACCEPTED/COMPLETED across multiple pages)
  for (let i = 1; i <= 20; i += 1) {
    const id = `meet_${String(i).padStart(2, "0")}`;
    const isReq = i % 2 === 0;
    const status = i === 2 ? "PENDING" : i === 3 ? "PENDING" : i === 4 ? "ACCEPTED" : "COMPLETED";
    seed[`meetings/${id}`] = {
      participantUids: [uid, "friend_a"],
      requesterId: isReq ? uid : "friend_a",
      requesterName: isReq ? "Alice RealName" : "Bob",
      hostId: isReq ? "friend_a" : uid,
      hostName: isReq ? "Bob" : "Alice RealName",
      status,
    };
  }

  const db = createAdminFakeDb(seed);
  const auth = createFakeAuth({ [uid]: { email: "alice@example.com" } });
  const taskScheduler = createFakeTaskScheduler();
  const env = {
    ACCOUNT_DELETION_GRACE_ENABLED: "true",
    ACCOUNT_DELETION_PROCESSING_ENABLED: "true",
    ACCOUNT_DELETION_DRY_RUN: "false",
  };

  // Inject a single version conflict on ev_shared_02 to prove cursor does NOT skip past conflicted doc.
  let conflictInjected = false;
  db.setOnBeforeTxGet((path) => {
    if (!conflictInjected && path === "events/ev_shared_02") {
      conflictInjected = true;
      db._versions.set(path, "v_external_concurrent_edit");
    }
  });

  // First task run pauses at ev_shared_02 conflict and schedules backoff continuation task
  let result = await processDeletionTask({
    payload: { uid, requestVersion: 1 },
    db,
    auth,
    env,
    nowMs,
    taskScheduler,
    maxSteps: 12,
    pageSizes: { events: 2, meetings: 6, friendships: 2 },
    deleteFieldValue: () => DELETE_SENTINEL,
    docIdField: DOC_ID_FIELD,
  });
  assert.equal(result.status, "PARTIAL");
  assert.equal(result.currentStage, "HOSTED_EVENTS");
  assert.equal(result.conflictErrorCode, "EVENT_ANONYMIZE_CONFLICT");
  assert.equal(result.stageCursor, "ev_shared_01"); // did NOT advance past ev_shared_02!
  assert.equal(auth.deleted.length, 0); // Auth MUST NOT be deleted yet!
  assert.equal(taskScheduler.tasks.length, 1);

  // Respects processingRetryAfter backoff on immediate duplicate execution
  const earlyRetry = await processDeletionTask({
    payload: { uid, requestVersion: 1 },
    db,
    auth,
    env,
    nowMs: nowMs + 60_000,
    taskScheduler,
    deleteFieldValue: () => DELETE_SENTINEL,
    docIdField: DOC_ID_FIELD,
  });
  assert.equal(earlyRetry.status, "SKIPPED");
  assert.equal(earlyRetry.reason, "RETRY_BACKOFF");

  // Run continuation tasks after backoff until COMPLETED
  let cursorTime = nowMs + CONFLICT_BACKOFF_MS + 1000;
  for (let round = 0; round < 10 && result.status !== "COMPLETED"; round += 1) {
    result = await processDeletionTask({
      payload: { uid, requestVersion: 1 },
      db,
      auth,
      env,
      nowMs: cursorTime,
      taskScheduler,
      maxSteps: 8,
      pageSizes: { events: 2, meetings: 6, friendships: 2 },
      deleteFieldValue: () => DELETE_SENTINEL,
      docIdField: DOC_ID_FIELD,
    });
    cursorTime += 1000;
  }

  assert.equal(result.status, "COMPLETED");
  assert.deepEqual(auth.deleted, [uid]);
  assert.equal(db._store.get(`accountDeletionRequests/${uid}`).emailStatus, "EMAIL_DISABLED");

  // Shared hosted events preserved & anonymized; COMPLETED event dropped stray cancelledAt
  for (let i = 1; i <= 4; i += 1) {
    const ev = db._store.get(`events/ev_shared_0${i}`);
    assert.ok(ev, `ev_shared_0${i} preserved`);
    assert.equal(ev.hostName, DELETED_MEMBER_NAME);
    assert.equal(ev.hostPhotoUrl, undefined);
    assert.equal(ev.bannerUrl, undefined);
    if (i === 4) {
      assert.equal(ev.status, "COMPLETED");
      assert.equal(ev.cancelledAt, undefined);
    } else {
      assert.equal(ev.status, "CANCELLED");
    }
  }
  assert.equal(db._store.has("events/ev_solo_05"), false);

  // Meetings updated/deleted/scrubbed
  assert.equal(db._store.has("meetings/meet_02"), false); // PENDING requester deleted
  assert.equal(db._store.get("meetings/meet_03").status, "DECLINED");
  assert.equal(db._store.get("meetings/meet_04").status, "CANCELLED");
  assert.equal(db._store.get("meetings/meet_20").requesterName, DELETED_MEMBER_NAME);

  // Friendship preserved with scrubbed display name
  const fr = db._store.get("friendships/fr_1");
  assert.ok(fr);
  assert.equal(fr.requesterName, DELETED_MEMBER_NAME);
  assert.equal(fr.recipientName, "Bob");

  // Protected collections untouched
  assert.ok(db._store.has("conversations/conv_shared"));
  assert.ok(db._store.has("conversations/conv_shared/messages/msg1"));
  assert.ok(db._store.has("reports/rep_kept"));
  assert.ok(db._store.has("notificationDeliveryLogs/log_kept"));

  // Post like count decremented cleanly; user singletons & username released
  assert.equal(db._store.get("posts/p_other").likesCount, 0);
  assert.equal(db._store.has(`users/${uid}`), false);
  assert.equal(db._store.has(`publicProfiles/${uid}`), false);
  assert.equal(db._store.has("usernames/alice_handle"), false);

  // Duplicate task after COMPLETED is a safe no-op
  const dupTask = await processDeletionTask({
    payload: { uid, requestVersion: 1 },
    db,
    auth,
    env,
    nowMs: cursorTime,
    taskScheduler,
    deleteFieldValue: () => DELETE_SENTINEL,
    docIdField: DOC_ID_FIELD,
  });
  assert.equal(dupTask.status, "SKIPPED");
  assert.equal(dupTask.reason, "COMPLETED");

  // Protected collection guard throws loudly
  assert.throws(() => assertAllowedDeletePath("conversations/c1"), /PROTECTED_COLLECTION_DELETE_BLOCKED/);
  assert.throws(() => assertAllowedDeletePath("reports/r1"), /PROTECTED_COLLECTION_DELETE_BLOCKED/);
  assert.throws(() => assertAllowedDeletePath("friendships/f1"), /PROTECTED_COLLECTION_DELETE_BLOCKED/);
  assert.throws(() => assertAllowedDeletePath("accountDeletionRequests/u1"), /PROTECTED_COLLECTION_DELETE_BLOCKED/);
});

test("reconcileAccountDeletions, race safety, RESTORED task no-op, and auth/user-not-found idempotency", async () => {
  const nowMs = Date.UTC(2027, 0, 10, 12, 0, 0);
  const db = createAdminFakeDb({
    "accountDeletionRequests/u_due": {
      uid: "u_due",
      status: "PENDING",
      requestVersion: 2,
      scheduledDeletionAt: new Date(nowMs - 1000),
      currentStage: "AUTH_USER",
    },
    "accountDeletionRequests/u_restored": {
      uid: "u_restored",
      status: "RESTORED",
      requestVersion: 1,
      scheduledDeletionAt: new Date(nowMs - 1000),
    },
    "accountDeletionRequests/u_active_lease": {
      uid: "u_active_lease",
      status: "PROCESSING",
      requestVersion: 1,
      scheduledDeletionAt: new Date(nowMs - 1000),
      processingLeaseUntil: new Date(nowMs + PROCESSING_LEASE_MS),
    },
    "accountDeletionRequests/u_backoff": {
      uid: "u_backoff",
      status: "PROCESSING",
      requestVersion: 1,
      scheduledDeletionAt: new Date(nowMs - 1000),
      processingLeaseUntil: null,
      processingRetryAfter: new Date(nowMs + 60_000),
    },
  });
  // Empty Auth store -> tests auth/user-not-found idempotent completion on AUTH_USER stage
  const auth = createFakeAuth({});
  const taskScheduler = createFakeTaskScheduler();

  // Disabled by default
  const disabled = await reconcileAccountDeletions({ db, auth, env: {}, nowMs, taskScheduler });
  assert.equal(disabled.status, "DISABLED");

  // Dry-run finds only u_due (skips restored, active lease, and backoff)
  const dry = await reconcileAccountDeletions({
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "true", ACCOUNT_DELETION_DRY_RUN: "true" },
    nowMs,
    taskScheduler,
  });
  assert.equal(dry.status, "DRY_RUN");
  assert.equal(dry.candidatesFound, 1);
  assert.equal(taskScheduler.tasks.length, 0);

  // Live reconcile schedules u_due task
  const live = await reconcileAccountDeletions({
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "true", ACCOUNT_DELETION_DRY_RUN: "false" },
    nowMs,
    taskScheduler,
  });
  assert.equal(live.tasksScheduled, 1);
  assert.equal(taskScheduler.tasks[0].uid, "u_due");

  // RESTORED task is safely skipped
  const skippedRestored = await processDeletionTask({
    payload: { uid: "u_restored", requestVersion: 1 },
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "true", ACCOUNT_DELETION_DRY_RUN: "false" },
    nowMs,
    taskScheduler,
  });
  assert.equal(skippedRestored.status, "SKIPPED");
  assert.equal(skippedRestored.reason, "RESTORED");

  // Claiming u_due blocks subsequent cancelAccountDeletion with 409
  const claim = await claimDeletionRequestForProcessing({
    db,
    uid: "u_due",
    expectedVersion: 2,
    nowMs,
    runId: "r1",
  });
  assert.equal(claim.claimed, true);
  await assert.rejects(
    () => cancelAccountDeletion({ authUid: "u_due", nowMs, db }),
    (err) => err.status === 409 && err.errorCode === "DELETION_ALREADY_PROCESSING"
  );

  // Release lease and finish AUTH_USER idempotently when user is already absent in Auth
  await db.doc("accountDeletionRequests/u_due").update({ processingLeaseUntil: null });
  const done = await processDeletionTask({
    payload: { uid: "u_due", requestVersion: 2 },
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "true", ACCOUNT_DELETION_DRY_RUN: "false" },
    nowMs: nowMs + 1000,
    taskScheduler,
  });
  assert.equal(done.status, "COMPLETED");
});

test("cancelledEventCleanup stays disabled/dry-run by default and preserves reports while deleting only eligible events", async () => {
  const nowMs = Date.UTC(2027, 1, 1, 3, 0, 0);
  const oldMs = nowMs - 40 * DAY_MS;
  const db = createAdminFakeDb({
    "events/ev_old": { status: "CANCELLED", cancelledAt: new Date(oldMs) },
    "events/ev_old/attendees/a1": { status: "APPROVED" },
    "eventInvitations/i1": { eventId: "ev_old" },
    "eventMemories/m1": { eventId: "ev_old" },
    "notifications/n1": { targetType: "EVENT", targetId: "ev_old" },
    "reports/r1": { targetType: "EVENT", targetId: "ev_old" },
    "events/ev_missing_ts": { status: "CANCELLED" }, // MUST skip
  });

  // Disabled default
  assert.equal((await runCancelledEventCleanup({ db, env: {}, nowMs, docIdField: DOC_ID_FIELD })).status, "DISABLED");

  // Dry-run finds only ev_old and deletes nothing
  const dry = await runCancelledEventCleanup({
    db,
    env: { CANCELLED_EVENT_CLEANUP_ENABLED: "true", CLEANUP_DRY_RUN: "true" },
    nowMs,
    docIdField: DOC_ID_FIELD,
  });
  assert.equal(dry.status, "DRY_RUN");
  assert.equal(dry.eligible, 1);
  assert.equal(dry.deletedEvents, 0);
  assert.ok(db._store.has("events/ev_old"));

  // Live run deletes ev_old + children, skips ev_missing_ts, preserves reports/r1
  const live = await runCancelledEventCleanup({
    db,
    env: { CANCELLED_EVENT_CLEANUP_ENABLED: "true", CLEANUP_DRY_RUN: "false" },
    nowMs,
    docIdField: DOC_ID_FIELD,
  });
  assert.equal(live.status, "OK");
  assert.equal(live.deletedEvents, 1);
  assert.equal(db._store.has("events/ev_old"), false);
  assert.equal(db._store.has("eventInvitations/i1"), false);
  assert.equal(db._store.has("eventMemories/m1"), false);
  assert.equal(db._store.has("notifications/n1"), false);
  assert.ok(db._store.has("events/ev_missing_ts"));
  assert.ok(db._store.has("reports/r1"));
});

test("deterministicDedupeKey matches existing trigger format across Worker and Functions", () => {
  const k1 = deterministicDedupeKey(["MESSAGE", "conv1", "msg1", "bob"]);
  const k2 = deterministicDedupeKey(["MESSAGE", "conv1", "msg1", "bob"]);
  assert.equal(k1, k2);
  assert.match(k1, /^notif_[a-f0-9]{32}$/);
});

test("notificationCore batches sendEachForMulticast into <= 500-token chunks and prunes stale tokens across chunks", async () => {
  const nowMs = Date.UTC(2026, 11, 30, 12, 0, 0);
  const seed = {};
  for (let i = 0; i < 505; i += 1) {
    seed[`users/heavy/fcmTokens/tok_${String(i).padStart(4, "0")}`] = {
      token: `fcm_device_token_value_${String(i).padStart(4, "0")}`,
    };
  }
  const db = createAdminFakeDb(seed);
  const batchSizes = [];
  const messaging = {
    async sendEachForMulticast(payload) {
      assert.ok(payload.tokens.length <= 500, "Must never exceed FCM 500-token batch limit");
      batchSizes.push(payload.tokens.length);
      const responses = payload.tokens.map((_, idx) => {
        if ((batchSizes.length === 1 && idx === 1) || (batchSizes.length === 2 && idx === 4)) {
          return { success: false, error: { code: "messaging/registration-token-not-registered" } };
        }
        return { success: true };
      });
      const failureCount = responses.filter((r) => !r.success).length;
      return { successCount: responses.length - failureCount, failureCount, responses };
    },
  };

  const out = await deliverNotification({
    db,
    messaging,
    nowProvider: () => new Date(nowMs),
    nowMsProvider: () => nowMs,
    event: {
      recipientId: "heavy",
      actorId: "alice",
      type: "EVENT",
      category: "EVENT_JOIN",
      title: "New attendee",
      body: "Alice joined",
      dedupeKey: "notif_505_batch_test",
    },
  });

  assert.deepEqual(batchSizes, [500, 5]);
  assert.equal(out.status, "PARTIAL_FAILURE");
  assert.equal(out.successCount, 503);
  assert.equal(out.failureCount, 2);
  assert.equal(out.prunedTokenCount, 2);
  assert.equal(db._store.has("users/heavy/fcmTokens/tok_0001"), false);
  assert.equal(db._store.has("users/heavy/fcmTokens/tok_0504"), false);
  assert.equal(db._store.has("users/heavy/fcmTokens/tok_0000"), true);
});

test("account deletion fails closed across API and pre-enqueued tasks when disabled or dry-run", async () => {
  const nowMs = Date.UTC(2027, 0, 10, 12, 0, 0);
  const db = createAdminFakeDb({
    "accountDeletionRequests/u_queued": {
      uid: "u_queued",
      status: "PENDING",
      requestVersion: 1,
      scheduledDeletionAt: new Date(nowMs - 1000),
      currentStage: "USER_SINGLETONS",
    },
    "users/u_queued": { displayName: "Should Stay" },
  });
  const auth = createFakeAuth({ u_queued: { email: "u@example.com" } });

  // API fails closed when ACCOUNT_DELETION_GRACE_ENABLED is false (default)
  await assert.rejects(
    () =>
      requestAccountDeletion({
        authUid: "u_queued",
        authTime: Math.floor(nowMs / 1000) - 30,
        nowMs,
        db,
        auth,
        env: {},
      }),
    (err) => err.status === 503 && err.errorCode === "DELETION_GRACE_DISABLED"
  );

  // Pre-enqueued task fails closed when processing disabled
  const disabledTask = await processDeletionTask({
    payload: { uid: "u_queued", requestVersion: 1 },
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "false", ACCOUNT_DELETION_DRY_RUN: "false" },
    nowMs,
  });
  assert.equal(disabledTask.status, "PROCESSING_DISABLED");
  assert.ok(db._store.has("users/u_queued"));

  // Pre-enqueued task fails closed when dry-run enabled
  const dryRunTask = await processDeletionTask({
    payload: { uid: "u_queued", requestVersion: 1 },
    db,
    auth,
    env: { ACCOUNT_DELETION_PROCESSING_ENABLED: "true", ACCOUNT_DELETION_DRY_RUN: "true" },
    nowMs,
  });
  assert.equal(dryRunTask.status, "DRY_RUN_SKIPPED");
  assert.ok(db._store.has("users/u_queued"));
  assert.equal(auth.deleted.length, 0);
});

