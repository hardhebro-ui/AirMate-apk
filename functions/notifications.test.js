"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const {
  DEFAULT_PREFS,
  channelIdForType,
  deterministicDedupeKey,
  isAllowedByPreferences,
  isInvalidTokenError,
  buildNotificationRecord,
  deliverNotification,
} = require("./notificationCore");

/**
 * Minimal in-memory Firestore fake implementing just enough of the Admin SDK surface
 * for deterministic unit testing of deliverNotification without any network calls.
 */
function createFakeDb(seed = {}) {
  const docs = new Map();
  for (const [path, data] of Object.entries(seed)) {
    docs.set(path, { ...data });
  }

  function makeSnap(path) {
    const data = docs.get(path);
    return {
      id: path.split("/").pop(),
      exists: data !== undefined,
      data: () => (data !== undefined ? { ...data } : undefined),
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
        if (options && options.merge && docs.has(path)) {
          docs.set(path, { ...docs.get(path), ...data });
        } else {
          docs.set(path, { ...data });
        }
      },
      async delete() {
        docs.delete(path);
      },
      collection(name) {
        return makeColRef(`${path}/${name}`);
      },
    };
  }

  function makeColRef(prefix) {
    return {
      doc(id) {
        return makeDocRef(`${prefix}/${id}`);
      },
      async get() {
        const prefixSlash = `${prefix}/`;
        const matched = [];
        for (const [path, data] of docs.entries()) {
          if (!path.startsWith(prefixSlash)) continue;
          const remainder = path.slice(prefixSlash.length);
          if (remainder.includes("/")) continue;
          matched.push({
            id: remainder,
            exists: true,
            data: () => ({ ...data }),
          });
        }
        return { docs: matched, empty: matched.length === 0 };
      },
    };
  }

  return {
    _docs: docs,
    collection(name) {
      return makeColRef(name);
    },
    async runTransaction(fn) {
      const tx = {
        async get(ref) {
          return makeSnap(ref.path);
        },
        set(ref, data, options) {
          if (options && options.merge && docs.has(ref.path)) {
            docs.set(ref.path, { ...docs.get(ref.path), ...data });
          } else {
            docs.set(ref.path, { ...data });
          }
        },
      };
      return fn(tx);
    },
  };
}

function createFakeMessaging(handler) {
  const calls = [];
  return {
    calls,
    async sendEachForMulticast(payload) {
      calls.push(payload);
      if (handler) return handler(payload);
      return {
        successCount: payload.tokens.length,
        failureCount: 0,
        responses: payload.tokens.map(() => ({ success: true })),
      };
    },
  };
}

test("deterministicDedupeKey produces safe, repeatable doc IDs", () => {
  const a = deterministicDedupeKey(["MESSAGE", "conv_1", "msg_1", "bob"]);
  const b = deterministicDedupeKey(["MESSAGE", "conv_1", "msg_1", "bob"]);
  const c = deterministicDedupeKey(["MESSAGE", "conv_1", "msg_2", "bob"]);

  assert.equal(a, b);
  assert.notEqual(a, c);
  assert.match(a, /^notif_[a-f0-9]{32}$/);
});

test("channelIdForType maps all AirMate notification types", () => {
  assert.equal(channelIdForType("MESSAGE"), "airmate_messages");
  assert.equal(channelIdForType("EVENT"), "airmate_events_meetups");
  assert.equal(channelIdForType("MEETUP"), "airmate_events_meetups");
  assert.equal(channelIdForType("FRIEND"), "airmate_social");
  assert.equal(channelIdForType("FEED"), "airmate_social");
  assert.equal(channelIdForType("SAFETY"), "airmate_important");
  assert.equal(channelIdForType("SYSTEM"), "airmate_important");
});

test("isAllowedByPreferences respects master toggle, category toggles, and mandatory safety policy", () => {
  assert.equal(isAllowedByPreferences("MESSAGE", "CHAT_MESSAGE", DEFAULT_PREFS), true);
  assert.equal(
    isAllowedByPreferences("MESSAGE", "CHAT_MESSAGE", { ...DEFAULT_PREFS, messages: false }),
    false
  );
  assert.equal(
    isAllowedByPreferences("EVENT", "EVENT_JOIN", { ...DEFAULT_PREFS, enabled: false }),
    false
  );
  // Security & safety updates cannot be muted by non-critical toggles
  assert.equal(
    isAllowedByPreferences("SAFETY", "SAFETY_UPDATE", {
      ...DEFAULT_PREFS,
      enabled: false,
      accountAndSafety: false,
    }),
    true
  );
  assert.equal(
    isAllowedByPreferences("SYSTEM", "ACCOUNT_SECURITY", { ...DEFAULT_PREFS, enabled: false }),
    true
  );
});

test("buildNotificationRecord enforces privacy-safe chat previews and length caps", () => {
  const msgRec = buildNotificationRecord(
    {
      recipientId: "bob",
      actorId: "alice",
      actorName: "Alice",
      type: "MESSAGE",
      title: "Alice",
      body: "Super secret phone number 555-0199",
      targetType: "CONVERSATION",
      targetId: "dm_alice_bob",
    },
    new Date("2026-12-24T00:00:00Z")
  );
  assert.equal(msgRec.body, "Sent you a message");

  const longRec = buildNotificationRecord(
    {
      recipientId: "bob",
      type: "EVENT",
      title: "T".repeat(150),
      body: "B".repeat(400),
    },
    new Date("2026-12-24T00:00:00Z")
  );
  assert.ok(longRec.title.length <= 100);
  assert.ok(longRec.body.length <= 300);
});

test("deliverNotification excludes self-actions", async () => {
  const db = createFakeDb();
  const messaging = createFakeMessaging();
  const res = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "alice",
      actorId: "alice",
      type: "FEED",
      category: "POST_LIKE",
      title: "New like",
      body: "Alice liked your post",
      targetType: "POST",
      targetId: "post_1",
    },
  });
  assert.equal(res.status, "SKIPPED_SELF");
  assert.equal(messaging.calls.length, 0);
  assert.equal(db._docs.size, 0);
});

test("deliverNotification suppresses blocked users in either direction", async () => {
  const db = createFakeDb({
    "users/bob/blockedUsers/alice": { blockerId: "bob", blockedUserId: "alice" },
    "users/bob/fcmTokens/tok_1": { token: "token_bob_valid_12345" },
  });
  const messaging = createFakeMessaging();

  const dir1 = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "bob",
      actorId: "alice",
      type: "MESSAGE",
      category: "CHAT_MESSAGE",
      title: "Alice",
      body: "Hey",
      targetType: "CONVERSATION",
      targetId: "dm_alice_bob",
    },
  });
  assert.equal(dir1.status, "SKIPPED_BLOCKED");

  const dir2 = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "alice",
      actorId: "bob",
      type: "MEETUP",
      category: "MEETUP_REQUEST",
      title: "Bob",
      body: "Meet?",
      targetType: "MEETING",
      targetId: "meet_1",
    },
  });
  assert.equal(dir2.status, "SKIPPED_BLOCKED");
  assert.equal(messaging.calls.length, 0);
});

test("deliverNotification respects recipient preferences and still delivers SAFETY alerts", async () => {
  const db = createFakeDb({
    "users/bob/notificationPreferences/default": {
      enabled: true,
      messages: false,
      events: false,
      meetups: false,
      friendships: false,
      feedActivity: false,
      accountAndSafety: false,
    },
    "users/bob/fcmTokens/tok_1": { token: "token_bob_valid_12345" },
  });
  const messaging = createFakeMessaging();

  const muted = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "bob",
      actorId: "alice",
      type: "MEETUP",
      category: "MEETUP_REQUEST",
      title: "Meetup request",
      body: "Alice wants to meet.",
      targetType: "MEETING",
      targetId: "meet_1",
    },
  });
  assert.equal(muted.status, "SKIPPED_PREF");
  assert.equal(messaging.calls.length, 0);

  const safety = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "bob",
      actorId: null,
      type: "SAFETY",
      category: "SAFETY_UPDATE",
      title: "Safety update",
      body: "Your safety report was received.",
      targetType: "SETTINGS",
      targetId: "rep_1",
    },
  });
  assert.equal(safety.status, "SENT");
  assert.equal(messaging.calls.length, 1);
});

test("deliverNotification sends multicast to multi-device tokens and prunes stale invalid tokens", async () => {
  const db = createFakeDb({
    "users/bob/fcmTokens/tok_good": { token: "token_good_device_1234" },
    "users/bob/fcmTokens/tok_stale": { token: "token_stale_device_5678" },
  });
  const messaging = createFakeMessaging((payload) => {
    assert.deepEqual(payload.tokens, ["token_good_device_1234", "token_stale_device_5678"]);
    return {
      successCount: 1,
      failureCount: 1,
      responses: [
        { success: true },
        { success: false, error: { code: "messaging/registration-token-not-registered" } },
      ],
    };
  });

  const res = await deliverNotification({
    db,
    messaging,
    event: {
      recipientId: "bob",
      actorId: "alice",
      actorName: "Alice",
      type: "FRIEND",
      category: "FRIENDSHIP_VERIFIED",
      title: "New verified friend",
      body: "You and Alice are now verified friends.",
      targetType: "FRIENDSHIP",
      targetId: "fr_1",
      dedupeKey: "notif_friend_test_1",
    },
  });

  assert.equal(res.status, "PARTIAL_FAILURE");
  assert.equal(res.successCount, 1);
  assert.equal(res.failureCount, 1);
  assert.equal(res.prunedTokenCount, 1);
  assert.equal(db._docs.has("users/bob/fcmTokens/tok_good"), true);
  assert.equal(db._docs.has("users/bob/fcmTokens/tok_stale"), false);
  assert.equal(db._docs.has("notifications/notif_friend_test_1"), true);
  assert.equal(isInvalidTokenError("messaging/invalid-registration-token"), true);
  assert.equal(isInvalidTokenError("messaging/internal-error"), false);
});

test("deliverNotification deduplicates retried events with same dedupeKey", async () => {
  const db = createFakeDb({
    "users/bob/fcmTokens/tok_1": { token: "token_bob_valid_12345" },
  });
  const messaging = createFakeMessaging();
  const event = {
    recipientId: "bob",
    actorId: "alice",
    actorName: "Alice",
    type: "EVENT",
    category: "EVENT_JOIN",
    title: "New attendee joined",
    body: "Alice joined Coffee Walk.",
    targetType: "EVENT",
    targetId: "ev_1",
    dedupeKey: "notif_retry_dedupe_1",
  };

  const first = await deliverNotification({ db, messaging, event });
  const second = await deliverNotification({ db, messaging, event });

  assert.equal(first.status, "SENT");
  assert.equal(second.status, "DUPLICATE_SKIPPED");
  assert.equal(messaging.calls.length, 1);
});

test("deliverNotification marks transient send failures as RETRYABLE_ERROR and allows retry", async () => {
  const db = createFakeDb({
    "users/bob/fcmTokens/tok_1": { token: "token_bob_valid_12345" },
  });
  let attempt = 0;
  const messaging = createFakeMessaging(() => {
    attempt += 1;
    if (attempt === 1) {
      const err = new Error("temporary failure");
      err.code = "messaging/server-unavailable";
      throw err;
    }
    return { successCount: 1, failureCount: 0, responses: [{ success: true }] };
  });

  const event = {
    recipientId: "bob",
    actorId: "alice",
    actorName: "Alice",
    type: "MESSAGE",
    category: "CHAT_MESSAGE",
    title: "Alice",
    body: "Hello",
    targetType: "CONVERSATION",
    targetId: "dm_1",
    dedupeKey: "notif_retry_after_error_1",
  };

  await assert.rejects(() => deliverNotification({ db, messaging, event }));
  assert.equal(
    db._docs.get("notificationDeliveryLogs/notif_retry_after_error_1").status,
    "RETRYABLE_ERROR"
  );

  const retry = await deliverNotification({ db, messaging, event });
  assert.equal(retry.status, "SENT");
  assert.equal(messaging.calls.length, 2);
});
