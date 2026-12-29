import test from "node:test";
import assert from "node:assert/strict";

import {
  verifyFirebaseIdToken,
  resetFirebaseKeyCacheForTests,
} from "../src/firebaseAuth.js";
import {
  getGoogleAccessToken,
  resetOAuthCacheForTests,
} from "../src/googleOAuth.js";
import {
  FirestoreRestClient,
  encodeFirestoreFields,
  decodeFirestoreFields,
} from "../src/firestoreRest.js";
import { createWorkerHandler } from "../src/index.js";

const PROJECT_ID = "project-life-1066c";

function b64url(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function b64urlJson(obj) {
  return b64url(new TextEncoder().encode(JSON.stringify(obj)));
}

async function generateRsaKeyPair() {
  return crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
}

async function exportPrivateKeyPem(privateKey) {
  const pkcs8 = new Uint8Array(await crypto.subtle.exportKey("pkcs8", privateKey));
  let binary = "";
  for (let i = 0; i < pkcs8.length; i += 1) {
    binary += String.fromCharCode(pkcs8[i]);
  }
  const b64 = btoa(binary);
  const lines = b64.match(/.{1,64}/g) || [];
  return `-----BEGIN PRIVATE KEY-----\n${lines.join("\n")}\n-----END PRIVATE KEY-----`;
}

async function signJwt(privateKey, kid, payload) {
  const headerB64 = b64urlJson({ alg: "RS256", typ: "JWT", kid });
  const payloadB64 = b64urlJson(payload);
  const input = `${headerB64}.${payloadB64}`;
  const sig = new Uint8Array(
    await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      privateKey,
      new TextEncoder().encode(input)
    )
  );
  return `${input}.${b64url(sig)}`;
}

function makeFakeFirestore(seed = {}) {
  const docs = new Map();
  let versionCounter = 1;
  for (const [path, data] of Object.entries(seed)) {
    docs.set(path, { data: { ...data }, updateTime: `2026-12-25T00:00:0${versionCounter}.000Z` });
    versionCounter += 1;
  }

  function nextTime() {
    versionCounter += 1;
    return `2026-12-25T00:01:${String(versionCounter % 60).padStart(2, "0")}.000Z`;
  }

  function getDocSync(path) {
    const entry = docs.get(path);
    if (!entry) return null;
    return {
      id: path.split("/").pop(),
      data: { ...entry.data },
      updateTime: entry.updateTime,
    };
  }

  function createAtomic(collectionPath, docId, payload) {
    const path = `${collectionPath}/${docId}`;
    if (docs.has(path)) return { created: false, conflict: true };
    const ut = nextTime();
    docs.set(path, { data: { ...payload }, updateTime: ut });
    return { created: true, conflict: false, id: docId, updateTime: ut };
  }

  function patch(path, fields, precondition) {
    const entry = docs.get(path);
    if (!entry) return { updated: false, conflict: true };
    if (precondition && entry.updateTime !== precondition) {
      return { updated: false, conflict: true };
    }
    docs.set(path, { data: { ...entry.data, ...fields }, updateTime: nextTime() });
    return { updated: true, conflict: false };
  }

  return {
    _docs: docs,
    async getConversation(id) { return getDocSync(`conversations/${id}`); },
    async getMessage(cid, mid) { return getDocSync(`conversations/${cid}/messages/${mid}`); },
    async getEvent(id) { return getDocSync(`events/${id}`); },
    async getEventAttendee(eid, uid) { return getDocSync(`events/${eid}/attendees/${uid}`); },
    async getEventComment(eid, cid) { return getDocSync(`events/${eid}/comments/${cid}`); },
    async getEventInvitation(id) { return getDocSync(`eventInvitations/${id}`); },
    async listApprovedEventAttendees(eid, limit = 15) {
      const prefix = `events/${eid}/attendees/`;
      const out = [];
      for (const [path, entry] of docs.entries()) {
        if (path.startsWith(prefix) && entry.data.status === "APPROVED") {
          out.push({ id: path.slice(prefix.length), data: { ...entry.data } });
        }
      }
      return out.slice(0, limit);
    },
    async getMeeting(id) { return getDocSync(`meetings/${id}`); },
    async getFriendship(id) { return getDocSync(`friendships/${id}`); },
    async getPost(id) { return getDocSync(`posts/${id}`); },
    async getPostLike(pid, uid) { return getDocSync(`posts/${pid}/likes/${uid}`); },
    async getReport(id) { return getDocSync(`reports/${id}`); },
    async getPublicProfile(uid) { return getDocSync(`publicProfiles/${uid}`); },
    async getUserBlock(a, b) { return getDocSync(`users/${a}/blockedUsers/${b}`); },
    async getNotificationPreferences(uid) { return getDocSync(`users/${uid}/notificationPreferences/default`); },
    async listFcmTokens(uid) {
      const prefix = `users/${uid}/fcmTokens/`;
      const out = [];
      for (const [path, entry] of docs.entries()) {
        if (path.startsWith(prefix)) {
          out.push({ id: path.slice(prefix.length), data: { ...entry.data } });
        }
      }
      return out;
    },
    async deleteFcmToken(uid, docId) {
      return docs.delete(`users/${uid}/fcmTokens/${docId}`);
    },
    async getDeliveryLog(key) { return getDocSync(`notificationDeliveryLogs/${key}`); },
    async createDeliveryLogAtomic(key, payload) { return createAtomic("notificationDeliveryLogs", key, payload); },
    async patchDeliveryLog(key, fields, pre) { return patch(`notificationDeliveryLogs/${key}`, fields, pre); },
    async createNotificationAtomic(key, record) { return createAtomic("notifications", key, record); },
  };
}

function makeEnv(serviceAccountJson = "{}") {
  return {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: "(default)",
    AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON: serviceAccountJson,
  };
}

function makeDispatchRequest(body, token = "valid-test-token") {
  return new Request("https://worker.example.com/v1/notifications/dispatch", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

test("Firebase ID token verification accepts valid RS256 token and rejects bad iss/aud/exp/signature", async () => {
  resetFirebaseKeyCacheForTests();
  const keys = await generateRsaKeyPair();
  const otherKeys = await generateRsaKeyPair();
  const pubJwk = await crypto.subtle.exportKey("jwk", keys.publicKey);
  pubJwk.kid = "kid-1";
  pubJwk.alg = "RS256";
  pubJwk.use = "sig";

  let jwkFetches = 0;
  const fakeFetch = async (url) => {
    assert.ok(url.includes("securetoken@system.gserviceaccount.com"));
    jwkFetches += 1;
    return new Response(JSON.stringify({ keys: [pubJwk] }), {
      status: 200,
      headers: { "Content-Type": "application/json", "Cache-Control": "max-age=3600" },
    });
  };

  const nowSec = Math.floor(Date.now() / 1000);
  const validToken = await signJwt(keys.privateKey, "kid-1", {
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: PROJECT_ID,
    sub: "alice_uid_1",
    iat: nowSec - 10,
    exp: nowSec + 300,
    auth_time: nowSec - 20,
  });

  const claims = await verifyFirebaseIdToken({
    authorizationHeader: `Bearer ${validToken}`,
    projectId: PROJECT_ID,
    fetchFn: fakeFetch,
    nowSec,
  });
  assert.equal(claims.uid, "alice_uid_1");
  assert.equal(jwkFetches, 1);

  // Cached JWK reused
  await verifyFirebaseIdToken({
    authorizationHeader: `Bearer ${validToken}`,
    projectId: PROJECT_ID,
    fetchFn: fakeFetch,
    nowSec,
  });
  assert.equal(jwkFetches, 1);

  // Invalid signature rejected
  const badSigToken = await signJwt(otherKeys.privateKey, "kid-1", {
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: PROJECT_ID,
    sub: "alice_uid_1",
    iat: nowSec - 10,
    exp: nowSec + 300,
  });
  await assert.rejects(() =>
    verifyFirebaseIdToken({
      authorizationHeader: `Bearer ${badSigToken}`,
      projectId: PROJECT_ID,
      fetchFn: fakeFetch,
      nowSec,
    })
  );

  // Wrong issuer rejected
  const badIss = await signJwt(keys.privateKey, "kid-1", {
    iss: "https://securetoken.google.com/other-project",
    aud: PROJECT_ID,
    sub: "alice_uid_1",
    iat: nowSec - 10,
    exp: nowSec + 300,
  });
  await assert.rejects(() =>
    verifyFirebaseIdToken({
      authorizationHeader: `Bearer ${badIss}`,
      projectId: PROJECT_ID,
      fetchFn: fakeFetch,
      nowSec,
    })
  );

  // Wrong audience rejected
  const badAud = await signJwt(keys.privateKey, "kid-1", {
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: "wrong-project",
    sub: "alice_uid_1",
    iat: nowSec - 10,
    exp: nowSec + 300,
  });
  await assert.rejects(() =>
    verifyFirebaseIdToken({
      authorizationHeader: `Bearer ${badAud}`,
      projectId: PROJECT_ID,
      fetchFn: fakeFetch,
      nowSec,
    })
  );

  // Expired token rejected
  const expired = await signJwt(keys.privateKey, "kid-1", {
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: PROJECT_ID,
    sub: "alice_uid_1",
    iat: nowSec - 600,
    exp: nowSec - 5,
  });
  await assert.rejects(() =>
    verifyFirebaseIdToken({
      authorizationHeader: `Bearer ${expired}`,
      projectId: PROJECT_ID,
      fetchFn: fakeFetch,
      nowSec,
    })
  );

  // Missing header rejected
  await assert.rejects(() =>
    verifyFirebaseIdToken({
      authorizationHeader: null,
      projectId: PROJECT_ID,
      fetchFn: fakeFetch,
      nowSec,
    })
  );
});

test("OAuth 2.0 service account token exchange caches and refreshes on expiry", async () => {
  resetOAuthCacheForTests();
  const keys = await generateRsaKeyPair();
  const pem = await exportPrivateKeyPem(keys.privateKey);
  const saJson = JSON.stringify({
    client_email: "airmate-worker-test@project-life-1066c.iam.gserviceaccount.com",
    private_key: pem,
    token_uri: "https://oauth2.googleapis.com/token",
  });

  let exchangeCount = 0;
  const fakeFetch = async (url, init) => {
    assert.equal(url, "https://oauth2.googleapis.com/token");
    assert.equal(init.method, "POST");
    assert.ok(String(init.body).includes("jwt-bearer"));
    exchangeCount += 1;
    return new Response(
      JSON.stringify({ access_token: `oauth_tok_${exchangeCount}`, expires_in: 3600 }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  };

  const t0 = 1_700_000_000_000;
  const tok1 = await getGoogleAccessToken({ serviceAccountJson: saJson, fetchFn: fakeFetch, nowMs: t0 });
  const tok2 = await getGoogleAccessToken({ serviceAccountJson: saJson, fetchFn: fakeFetch, nowMs: t0 + 60_000 });
  assert.equal(tok1, "oauth_tok_1");
  assert.equal(tok2, "oauth_tok_1");
  assert.equal(exchangeCount, 1);

  // Past refresh window -> refreshes automatically
  const tok3 = await getGoogleAccessToken({ serviceAccountJson: saJson, fetchFn: fakeFetch, nowMs: t0 + 3_550_000 });
  assert.equal(tok3, "oauth_tok_2");
  assert.equal(exchangeCount, 2);

  // Disallowed token_uri rejected
  const badSa = JSON.stringify({
    client_email: "bad@example.com",
    private_key: pem,
    token_uri: "https://evil.example.com/token",
  });
  await assert.rejects(() =>
    getGoogleAccessToken({ serviceAccountJson: badSa, fetchFn: fakeFetch, nowMs: t0 })
  );
});

test("Worker guards health, methods, content-type, size limit, forbidden fields, and invalid eventType", async () => {
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "alice" }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => makeFakeFirestore(),
  });

  const health = await handler.fetch(new Request("https://w.example.com/health"), makeEnv());
  assert.equal(health.status, 200);
  const healthJson = await health.json();
  assert.equal(healthJson.ok, true);

  assert.equal(
    (await handler.fetch(new Request("https://w.example.com/unknown"), makeEnv())).status,
    404
  );
  assert.equal(
    (await handler.fetch(new Request("https://w.example.com/v1/notifications/dispatch", { method: "GET" }), makeEnv())).status,
    405
  );
  assert.equal(
    (
      await handler.fetch(
        new Request("https://w.example.com/v1/notifications/dispatch", {
          method: "POST",
          headers: { "Content-Type": "text/plain" },
          body: "hi",
        }),
        makeEnv()
      )
    ).status,
    415
  );
  assert.equal(
    (await handler.fetch(makeDispatchRequest("x".repeat(5000)), makeEnv())).status,
    413
  );
  assert.equal(
    (await handler.fetch(makeDispatchRequest({ eventType: "CHAT_MESSAGE", recipientUid: "bob" }), makeEnv())).status,
    400
  );
  assert.equal(
    (await handler.fetch(makeDispatchRequest({ eventType: "CHAT_MESSAGE", title: "spoof" }), makeEnv())).status,
    400
  );
  assert.equal(
    (await handler.fetch(makeDispatchRequest({ eventType: "UNKNOWN_EVENT" }), makeEnv())).status,
    400
  );
});

test("CHAT_MESSAGE validates sender, excludes sender, enforces privacy-safe preview, deduplicates concurrent calls, and cleans stale FCM tokens", async () => {
  const fs = makeFakeFirestore({
    "conversations/dm_alice_bob": {
      participantUids: ["alice", "bob"],
      title: "Alice & Bob",
    },
    "conversations/dm_alice_bob/messages/msg_1": {
      conversationId: "dm_alice_bob",
      senderId: "alice",
      participantUids: ["alice", "bob"],
      text: "My private address is 123 Secret St",
    },
    "publicProfiles/alice": { displayName: "Alice" },
    "users/bob/fcmTokens/tok_good": { token: "token_bob_good_1234567890" },
    "users/bob/fcmTokens/tok_stale": { token: "token_bob_stale_0987654321" },
  });

  const fcmPayloads = [];
  const fakeFetch = async (url, init) => {
    if (url.includes("/messages:send")) {
      const payload = JSON.parse(init.body);
      fcmPayloads.push(payload);
      if (payload.message.token === "token_bob_stale_0987654321") {
        return new Response(
          JSON.stringify({
            error: {
              status: "NOT_FOUND",
              details: [{ errorCode: "UNREGISTERED" }],
            },
          }),
          { status: 404, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(JSON.stringify({ name: "projects/project-life-1066c/messages/1" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }
    throw new Error(`Unexpected fetch: ${url}`);
  };

  let callerUid = "bob";
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: callerUid }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    fetchFn: fakeFetch,
  });

  // Spoof attempt: Bob tries to dispatch Alice's message -> 403
  const spoofRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "CHAT_MESSAGE",
      sourceIds: { conversationId: "dm_alice_bob", messageId: "msg_1" },
    }),
    makeEnv()
  );
  assert.equal(spoofRes.status, 403);
  assert.equal(fcmPayloads.length, 0);

  // Concurrent legitimate dispatch from Alice -> only ONE actually sends
  callerUid = "alice";
  const reqBody = {
    eventType: "CHAT_MESSAGE",
    sourceIds: { conversationId: "dm_alice_bob", messageId: "msg_1" },
  };
  const [res1, res2] = await Promise.all([
    handler.fetch(makeDispatchRequest(reqBody), makeEnv()),
    handler.fetch(makeDispatchRequest(reqBody), makeEnv()),
  ]);
  const j1 = await res1.json();
  const j2 = await res2.json();
  const allStatuses = [...j1.outcomes, ...j2.outcomes].map((o) => o.status).sort();
  assert.deepEqual(allStatuses, ["DUPLICATE_SKIPPED", "PARTIAL_FAILURE"]);
  assert.equal(fcmPayloads.length, 2); // 1 good + 1 stale device for single send

  // Verify privacy-safe body and zero raw token leakage in response
  assert.equal(fcmPayloads[0].message.notification.body, "Sent you a message");
  assert.equal(fcmPayloads[0].message.android.notification.channel_id, "airmate_messages");
  assert.ok(!JSON.stringify(j1).includes("token_bob_"));
  assert.ok(!JSON.stringify(j2).includes("token_bob_"));

  // Verify stale token deleted and good token preserved
  assert.equal(fs._docs.has("users/bob/fcmTokens/tok_good"), true);
  assert.equal(fs._docs.has("users/bob/fcmTokens/tok_stale"), false);
});

test("Blocked users and disabled preferences suppress delivery while SAFETY still delivers", async () => {
  const fs = makeFakeFirestore({
    "users/bob/blockedUsers/alice": { blockerId: "bob", blockedUserId: "alice" },
    "posts/post_1": { authorId: "bob" },
    "posts/post_1/likes/alice": { postId: "post_1", userId: "alice" },
    "users/bob/fcmTokens/tok_1": { token: "token_bob_valid_123456" },
    "users/charlie/notificationPreferences/default": {
      enabled: false,
      messages: false,
      events: false,
      meetups: false,
      friendships: false,
      feedActivity: false,
      accountAndSafety: false,
    },
    "users/charlie/fcmTokens/tok_c": { token: "token_charlie_valid_12345" },
    "meetings/meet_c": {
      requesterId: "alice",
      hostId: "charlie",
      title: "Coffee",
      status: "PENDING",
      requesterName: "Alice",
    },
    "reports/rep_c": {
      reporterId: "charlie",
      targetType: "USER",
      targetId: "bad_user",
      reason: "CONFIDENTIAL HARASSMENT DETAILS",
    },
  });

  const sent = [];
  const fakeFetch = async (url, init) => {
    sent.push(JSON.parse(init.body));
    return new Response("{}", { status: 200 });
  };

  let callerUid = "alice";
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: callerUid }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    fetchFn: fakeFetch,
  });

  // Blocked user post like suppressed
  const likeRes = await (
    await handler.fetch(
      makeDispatchRequest({ eventType: "POST_LIKE", sourceIds: { postId: "post_1" } }),
      makeEnv()
    )
  ).json();
  assert.equal(likeRes.outcomes[0].status, "SKIPPED_BLOCKED");

  // Master-off preferences suppress meetup request
  const meetRes = await (
    await handler.fetch(
      makeDispatchRequest({ eventType: "MEETUP_REQUEST", sourceIds: { meetingId: "meet_c" } }),
      makeEnv()
    )
  ).json();
  assert.equal(meetRes.outcomes[0].status, "SKIPPED_PREF");
  assert.equal(sent.length, 0);

  // Safety report confirmation ALWAYS delivers & never leaks confidential reason
  callerUid = "charlie";
  const safetyRes = await (
    await handler.fetch(
      makeDispatchRequest({ eventType: "SAFETY_REPORT_ACK", sourceIds: { reportId: "rep_c" } }),
      makeEnv()
    )
  ).json();
  assert.equal(safetyRes.outcomes[0].status, "SENT");
  assert.equal(sent.length, 1);
  assert.ok(!sent[0].message.notification.body.includes("CONFIDENTIAL"));
  assert.ok(!sent[0].message.notification.body.includes("bad_user"));
});

test("FRIENDSHIP_VERIFIED requires mutual completion and transient FCM 503 marks retryable then succeeds", async () => {
  const fs = makeFakeFirestore({
    "meetings/meet_incomplete": {
      requesterId: "alice",
      hostId: "bob",
      status: "IN_PROGRESS",
      requesterConfirmedCompleted: true,
      hostConfirmedCompleted: false,
    },
    "friendships/alice_bob_bad": {
      requesterId: "alice",
      recipientId: "bob",
      participantUids: ["alice", "bob"],
      status: "VERIFIED",
      sourceMeetingId: "meet_incomplete",
    },
    "meetings/meet_done": {
      requesterId: "alice",
      hostId: "bob",
      status: "COMPLETED",
      requesterConfirmedCompleted: true,
      hostConfirmedCompleted: true,
    },
    "friendships/alice_bob": {
      requesterId: "alice",
      recipientId: "bob",
      participantUids: ["alice", "bob"],
      status: "VERIFIED",
      sourceMeetingId: "meet_done",
      requesterName: "Alice",
      recipientName: "Bob",
    },
    "users/alice/fcmTokens/tok_a": { token: "token_alice_valid_12345" },
    "users/bob/fcmTokens/tok_b": { token: "token_bob_valid_123456" },
  });

  let fcmCallCount = 0;
  let failTransient = true;
  const fakeFetch = async () => {
    fcmCallCount += 1;
    if (failTransient) {
      return new Response(
        JSON.stringify({ error: { status: "UNAVAILABLE" } }),
        { status: 503, headers: { "Content-Type": "application/json" } }
      );
    }
    return new Response("{}", { status: 200 });
  };

  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "alice" }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    fetchFn: fakeFetch,
  });

  // Incomplete source meeting rejected (409)
  const badRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "FRIENDSHIP_VERIFIED",
      sourceIds: { friendshipId: "alice_bob_bad" },
    }),
    makeEnv()
  );
  assert.equal(badRes.status, 409);

  // Transient 503 returns 503 + retryable: true
  const retryableRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "FRIENDSHIP_VERIFIED",
      sourceIds: { friendshipId: "alice_bob" },
    }),
    makeEnv()
  );
  assert.equal(retryableRes.status, 503);
  const retryableJson = await retryableRes.json();
  assert.equal(retryableJson.retryable, true);

  // Recovery retry succeeds cleanly
  failTransient = false;
  const okRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "FRIENDSHIP_VERIFIED",
      sourceIds: { friendshipId: "alice_bob" },
    }),
    makeEnv()
  );
  assert.equal(okRes.status, 200);
  const okJson = await okRes.json();
  assert.equal(okJson.ok, true);
  assert.equal(okJson.count, 2);
  assert.ok(fcmCallCount >= 2);
});

test("FirestoreRestClient maps HTTP 503 cleanly and encodes/decodes typed fields accurately", async () => {
  const sample = {
    str: "hello",
    intVal: 42,
    boolVal: true,
    arr: ["a", "b"],
    ts: new Date("2026-12-25T00:00:00.000Z"),
  };
  const encoded = encodeFirestoreFields(sample);
  const decoded = decodeFirestoreFields(encoded);
  assert.equal(decoded.str, "hello");
  assert.equal(decoded.intVal, 42);
  assert.equal(decoded.boolVal, true);
  assert.deepEqual(decoded.arr, ["a", "b"]);
  assert.equal(decoded.ts, "2026-12-25T00:00:00.000Z");

  const rest = new FirestoreRestClient({
    projectId: PROJECT_ID,
    accessToken: "fake",
    fetchFn: async () => new Response("unavailable", { status: 503 }),
  });
  await assert.rejects(
    () => rest.getEvent("ev_1"),
    (err) => err && err.status === 503
  );
  assert.throws(
    () => rest.getEvent("../secret/path"),
    (err) => err && err.status === 400
  );
});

test("EVENT_JOIN notifies host with correct fields, excludes actor, respects event prefs, and supports rejoin keys", async () => {
  const fs = makeFakeFirestore({
    "events/ev_test_1": {
      hostId: "host_a",
      hostName: "Host A",
      title: "AirMate Notification Test",
      status: "ACTIVE",
    },
    "events/ev_test_1/attendees/user_b": {
      eventId: "ev_test_1",
      userId: "user_b",
      displayName: "Member B",
      status: "APPROVED",
    },
    "events/ev_test_1/attendees/host_a": {
      eventId: "ev_test_1",
      userId: "host_a",
      displayName: "Host A",
      status: "APPROVED",
    },
    "users/host_a/fcmTokens/tok_phone_a": { token: "token_host_a_phone_1234567890" },
  });

  const sent = [];
  const fakeFetch = async (url, init) => {
    sent.push({ url, payload: JSON.parse(init.body) });
    return new Response(JSON.stringify({ name: "projects/project-life-1066c/messages/ev1" }), {
      status: 200,
      headers: { "Content-Type": "application/json" },
    });
  };

  let callerUid = "user_b";
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: callerUid }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    fetchFn: fakeFetch,
  });

  // 1. User B joins -> Host A receives notification & Notification Center doc
  const res1 = await handler.fetch(
    makeDispatchRequest({
      eventType: "EVENT_JOIN",
      sourceIds: { eventId: "ev_test_1" },
      idempotencyKey: "join_ev_test_1_user_b_APPROVED_1001",
    }),
    makeEnv()
  );
  assert.equal(res1.status, 200);
  const j1 = await res1.json();
  assert.equal(j1.ok, true);
  assert.equal(j1.outcomes[0].status, "SENT");
  assert.equal(j1.outcomes[0].tokenCount, 1);
  assert.equal(j1.outcomes[0].notificationWritten, true);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].payload.message.android.notification.channel_id, "airmate_events_meetups");
  assert.equal(sent[0].payload.message.data.targetType, "EVENT");
  assert.equal(sent[0].payload.message.data.targetId, "ev_test_1");
  assert.equal(sent[0].payload.message.data.secondaryId, "user_b");

  const notifDocs = [...fs._docs.entries()].filter(([k]) => k.startsWith("notifications/"));
  assert.equal(notifDocs.length, 1);
  assert.equal(notifDocs[0][1].data.userId, "host_a");
  assert.equal(notifDocs[0][1].data.type, "EVENT");
  assert.equal(notifDocs[0][1].data.category, "EVENT_JOIN");
  assert.equal(notifDocs[0][1].data.actorId, "user_b");

  // 2. Duplicate retry with same idempotencyKey is skipped
  const dupRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_test_1" },
        idempotencyKey: "join_ev_test_1_user_b_APPROVED_1001",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(dupRes.outcomes[0].status, "DUPLICATE_SKIPPED");
  assert.equal(sent.length, 1);

  // 3. Re-join attempt with new idempotencyKey notifies host again
  const rejoinRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_test_1" },
        idempotencyKey: "join_ev_test_1_user_b_APPROVED_2002",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(rejoinRes.outcomes[0].status, "SENT");
  assert.equal(sent.length, 2);

  // 4. Host joining own event never sends self-notification
  callerUid = "host_a";
  const selfRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_test_1" },
        idempotencyKey: "join_self_1",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(selfRes.count, 0);
  assert.equal(sent.length, 2);

  // 5. Missing attendee record rejected (404)
  callerUid = "outsider_c";
  const missingAttRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "EVENT_JOIN",
      sourceIds: { eventId: "ev_test_1" },
      idempotencyKey: "join_outsider_1",
    }),
    makeEnv()
  );
  assert.equal(missingAttRes.status, 404);

  // 6. Event preference off suppresses EVENT_JOIN while SAFETY remains enabled
  fs._docs.set("users/host_a/notificationPreferences/default", {
    data: {
      enabled: true,
      messages: true,
      events: false,
      meetups: true,
      friendships: true,
      feedActivity: true,
      accountAndSafety: true,
    },
    updateTime: "2026-12-25T00:05:00.000Z",
  });
  callerUid = "user_b";
  const prefOffRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_test_1" },
        idempotencyKey: "join_ev_test_1_user_b_APPROVED_3003",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(prefOffRes.outcomes[0].status, "SKIPPED_PREF");
  assert.equal(sent.length, 2);
});

test("EVENT_JOIN handles NO_TOKENS, invalid ID token, FCM PERMISSION_DENIED error codes, and stale IN_FLIGHT recovery", async () => {
  const fs = makeFakeFirestore({
    "events/ev_no_tok": {
      hostId: "host_no_tok",
      title: "No Token Event",
      status: "ACTIVE",
    },
    "events/ev_no_tok/attendees/user_b": {
      eventId: "ev_no_tok",
      userId: "user_b",
      displayName: "Member B",
      status: "APPROVED",
    },
    "events/ev_perm_fail": {
      hostId: "host_perm",
      title: "Perm Fail Event",
      status: "ACTIVE",
    },
    "events/ev_perm_fail/attendees/user_b": {
      eventId: "ev_perm_fail",
      userId: "user_b",
      displayName: "Member B",
      status: "APPROVED",
    },
    "users/host_perm/fcmTokens/tok_1": { token: "token_host_perm_1234567890" },
  });

  const invalidAuthHandler = createWorkerHandler({
    verifyFirebaseIdToken: async () => {
      const err = new Error("Token has expired");
      err.status = 401;
      throw err;
    },
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
  });
  const unauthRes = await invalidAuthHandler.fetch(
    makeDispatchRequest({ eventType: "EVENT_JOIN", sourceIds: { eventId: "ev_no_tok" } }, "bad"),
    makeEnv()
  );
  assert.equal(unauthRes.status, 401);

  let mode = "ok";
  let nowDate = new Date("2026-12-25T10:00:00.000Z");
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "user_b" }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    nowProvider: () => nowDate,
    fetchFn: async () => {
      if (mode === "perm_denied") {
        return new Response(
          JSON.stringify({ error: { status: "PERMISSION_DENIED" } }),
          { status: 403, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(JSON.stringify({ name: "projects/project-life-1066c/messages/ok" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    },
  });

  // Missing FCM token writes Notification Center doc and surfaces NO_TOKENS code safely
  const noTokRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_no_tok" },
        idempotencyKey: "notok_1",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(noTokRes.outcomes[0].status, "NO_TOKENS");
  assert.equal(noTokRes.outcomes[0].notificationWritten, true);
  assert.equal(noTokRes.outcomes[0].tokenCount, 0);
  assert.deepEqual(noTokRes.outcomes[0].errorCodes, ["NO_TOKENS"]);

  // Permanent FCM error surfaces safe errorCodes without leaking token
  mode = "perm_denied";
  const permRes = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_perm_fail" },
        idempotencyKey: "perm_1",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(permRes.outcomes[0].status, "FAILED");
  assert.deepEqual(permRes.outcomes[0].errorCodes, ["PERMISSION_DENIED"]);
  assert.ok(!JSON.stringify(permRes).includes("token_host_perm"));

  // Unexpected throw after claiming IN_FLIGHT rolls delivery log back to RETRYABLE_ERROR
  const origListTokens = fs.listFcmTokens;
  fs.listFcmTokens = async () => {
    const err = new Error("Simulated Firestore blip");
    err.status = 503;
    err.errorCode = "UNAVAILABLE";
    throw err;
  };
  const crashRes = await handler.fetch(
    makeDispatchRequest({
      eventType: "EVENT_JOIN",
      sourceIds: { eventId: "ev_perm_fail" },
      idempotencyKey: "recover_1",
    }),
    makeEnv()
  );
  assert.equal(crashRes.status, 503);
  const logEntry = [...fs._docs.entries()].find(
    ([k, v]) => k.startsWith("notificationDeliveryLogs/") && v.data.lastErrorCode === "UNAVAILABLE"
  );
  assert.ok(logEntry, "Delivery log should roll back from IN_FLIGHT to RETRYABLE_ERROR");
  assert.equal(logEntry[1].data.status, "RETRYABLE_ERROR");

  // Retry succeeds cleanly once Firestore recovers
  fs.listFcmTokens = origListTokens;
  mode = "ok";
  nowDate = new Date("2026-12-25T10:06:00.000Z");
  const retryOk = await (
    await handler.fetch(
      makeDispatchRequest({
        eventType: "EVENT_JOIN",
        sourceIds: { eventId: "ev_perm_fail" },
        idempotencyKey: "recover_1",
      }),
      makeEnv()
    )
  ).json();
  assert.equal(retryOk.outcomes[0].status, "SENT");
});

test("POST /v1/notifications/test sends self-only rate-limited push and rejects forbidden fields", async () => {
  const fs = makeFakeFirestore({
    "users/alice/fcmTokens/tok_alice": { token: "token_alice_live_test_1234567890" },
  });
  const sent = [];
  let nowMs = Date.parse("2026-12-27T17:00:10.000Z");

  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "alice" }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    nowProvider: () => new Date(nowMs),
    fetchFn: async (_url, init) => {
      sent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({ name: "projects/project-life-1066c/messages/test1" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    },
  });

  const makeTestReq = (body) =>
    new Request("https://worker.example/v1/notifications/test", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer valid_token",
      },
      body: JSON.stringify(body),
    });

  // Forbidden recipient/content spoofing rejected with 400
  const spoofRes = await handler.fetch(
    makeTestReq({ recipientUid: "bob", title: "Spoof" }),
    makeEnv()
  );
  assert.equal(spoofRes.status, 400);
  assert.equal(sent.length, 0);

  // First self-test succeeds and sends strictly to caller's token
  const firstRes = await handler.fetch(makeTestReq({}), makeEnv());
  assert.equal(firstRes.status, 200);
  const firstJson = await firstRes.json();
  assert.equal(firstJson.outcomes[0].status, "SENT");
  assert.equal(sent.length, 1);
  assert.equal(sent[0].message.token, "token_alice_live_test_1234567890");
  assert.equal(sent[0].message.data.targetType, "SETTINGS");
  assert.equal(sent[0].message.data.category, "PUSH_TEST");
  assert.equal(sent[0].message.android.notification.channel_id, "airmate_important");

  // Repeat inside the same minute bucket is deduplicated
  nowMs += 20_000;
  const dupJson = await (await handler.fetch(makeTestReq({}), makeEnv())).json();
  assert.equal(dupJson.outcomes[0].status, "DUPLICATE_SKIPPED");
  assert.equal(sent.length, 1);

  // Next minute bucket allows another self-test
  nowMs += 60_000;
  const nextJson = await (await handler.fetch(makeTestReq({}), makeEnv())).json();
  assert.equal(nextJson.outcomes[0].status, "SENT");
  assert.equal(sent.length, 2);
});

test("EVENT_COMPLETED verifies host and status, rejects EVENT_UPDATED on completed events, and notifies approved attendees once", async () => {
  const fs = makeFakeFirestore({
    "events/ev_active": {
      hostId: "host_1",
      hostName: "Maya",
      title: "Sunday Run",
      status: "ACTIVE",
    },
    "events/ev_done": {
      hostId: "host_1",
      hostName: "Maya",
      title: "Sunday Run",
      status: "COMPLETED",
    },
    "events/ev_done/attendees/att_1": { status: "APPROVED" },
    "events/ev_done/attendees/att_pending": { status: "PENDING" },
    "users/att_1/fcmTokens/tok_1": { token: "token_att1_valid_1234567890" },
    "users/att_pending/fcmTokens/tok_p": { token: "token_pending_valid_1234567" },
  });

  const sent = [];
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async (args) => {
      const h = args.authorizationHeader || "";
      return { uid: h.includes("other") ? "not_host" : "host_1" };
    },
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    fetchFn: async (_url, init) => {
      sent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({ name: "projects/project-life-1066c/messages/evdone" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    },
  });

  const makeReq = (body, token = "host_token") =>
    new Request("https://worker.example/v1/notifications/dispatch", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify(body),
    });

  // Non-host rejected with 403
  assert.equal(
    (await handler.fetch(makeReq({ eventType: "EVENT_COMPLETED", sourceIds: { eventId: "ev_done" } }, "other"), makeEnv())).status,
    403
  );

  // Active event cannot dispatch EVENT_COMPLETED -> 409
  assert.equal(
    (await handler.fetch(makeReq({ eventType: "EVENT_COMPLETED", sourceIds: { eventId: "ev_active" } }), makeEnv())).status,
    409
  );

  // Completed event cannot dispatch EVENT_UPDATED -> 409
  assert.equal(
    (await handler.fetch(makeReq({ eventType: "EVENT_UPDATED", sourceIds: { eventId: "ev_done" } }), makeEnv())).status,
    409
  );

  // Valid host dispatch notifies approved attendee only (not pending attendee or host)
  const okRes = await handler.fetch(
    makeReq({ eventType: "EVENT_COMPLETED", sourceIds: { eventId: "ev_done" }, idempotencyKey: "complete_ev_done" }),
    makeEnv()
  );
  assert.equal(okRes.status, 200);
  const okJson = await okRes.json();
  assert.equal(okJson.count, 1);
  assert.equal(okJson.outcomes[0].status, "SENT");
  assert.equal(sent.length, 1);
  assert.equal(sent[0].message.token, "token_att1_valid_1234567890");
  assert.equal(sent[0].message.data.category, "EVENT_COMPLETED");
  assert.equal(sent[0].message.data.secondaryId, "COMPLETED");
  assert.equal(sent[0].message.notification.title, "Event completed");

  // Duplicate dispatch is skipped safely
  const dupJson = await (
    await handler.fetch(
      makeReq({ eventType: "EVENT_COMPLETED", sourceIds: { eventId: "ev_done" }, idempotencyKey: "complete_ev_done" }),
      makeEnv()
    )
  ).json();
  assert.equal(dupJson.outcomes[0].status, "DUPLICATE_SKIPPED");
  assert.equal(sent.length, 1);
});

test("POST /v1/account/cleanup rejects client UID, stale auth_time, and unauthenticated requests", async () => {
  const fs = makeFakeFirestore();
  let nowSec = 1_800_000_000;
  let authClaim = { uid: "alice", authTime: nowSec - 60 };
  let rejectAuth = false;

  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => {
      if (rejectAuth) {
        const err = new Error("Token expired");
        err.status = 401;
        throw err;
      }
      return authClaim;
    },
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    nowProvider: () => new Date(nowSec * 1000),
  });

  const makeReq = (body, method = "POST") =>
    new Request("https://worker.example.com/v1/account/cleanup", {
      method,
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer valid_token",
      },
      body: method === "POST" ? JSON.stringify(body) : undefined,
    });

  // Wrong HTTP method rejected
  assert.equal((await handler.fetch(makeReq({}, "GET"), makeEnv())).status, 405);

  // Client-supplied UID or path strictly rejected (never trusted)
  assert.equal((await handler.fetch(makeReq({ uid: "bob" }), makeEnv())).status, 400);
  assert.equal((await handler.fetch(makeReq({ userId: "bob" }), makeEnv())).status, 400);
  assert.equal((await handler.fetch(makeReq({ path: "users/bob" }), makeEnv())).status, 400);

  // Unauthenticated token rejected with 401
  rejectAuth = true;
  assert.equal((await handler.fetch(makeReq({}), makeEnv())).status, 401);
  rejectAuth = false;

  // Stale auth_time (> 15 minutes old) rejected with 403 RECENT_LOGIN_REQUIRED
  authClaim = { uid: "alice", authTime: nowSec - 901 };
  const staleRes = await handler.fetch(makeReq({}), makeEnv());
  assert.equal(staleRes.status, 403);
  const staleJson = await staleRes.json();
  assert.equal(staleJson.errorCode, "RECENT_LOGIN_REQUIRED");
});

test("POST /v1/account/cleanup removes only authenticated user's invitations, event comments, and post likes while preserving other users' content and decrementing likesCount atomically", async () => {
  const fs = makeFakeFirestore({
    // Invitations
    "eventInvitations/ev1_alice": { eventId: "ev1", hostId: "bob", inviteeId: "alice", status: "PENDING" },
    "eventInvitations/ev1_charlie": { eventId: "ev1", hostId: "bob", inviteeId: "charlie", status: "PENDING" },
    // Events & comments
    "events/ev1": { hostId: "bob", title: "Bob's Event", status: "ACTIVE" },
    "events/ev1/comments/c_alice": { eventId: "ev1", authorId: "alice", text: "See you there!" },
    "events/ev1/comments/c_bob": { eventId: "ev1", authorId: "bob", text: "Welcome everyone!" },
    // Posts & likes
    "posts/p1": { authorId: "bob", likesCount: 2, text: "Great sunset" },
    "posts/p1/likes/alice": { postId: "p1", userId: "alice" },
    "posts/p1/likes/bob": { postId: "p1", userId: "bob" },
    "posts/p_zero": { authorId: "charlie", likesCount: 0, text: "Zero count guard" },
    "posts/p_zero/likes/alice": { postId: "p_zero", userId: "alice" },
    // Conversations & messages (must NEVER be touched)
    "conversations/dm_alice_bob": { participantUids: ["alice", "bob"] },
    "conversations/dm_alice_bob/messages/m1": { senderId: "alice", text: "hi" },
    // Reports (must NEVER be touched)
    "reports/rep_1": { reporterId: "alice", targetType: "USER", targetId: "bad" },
  });

  // Attach cleanup helpers matching FirestoreRestClient contract
  fs.listEventInvitationsForInvitee = async (uid, limit) => {
    const out = [];
    for (const [path, entry] of fs._docs.entries()) {
      if (path.startsWith("eventInvitations/") && entry.data.inviteeId === uid) {
        out.push({ id: path.split("/").pop(), path, data: { ...entry.data } });
      }
    }
    return out.slice(0, limit);
  };
  fs.listEventCommentsByAuthor = async (uid, limit) => {
    const out = [];
    for (const [path, entry] of fs._docs.entries()) {
      if (/^events\/[^/]+\/comments\/[^/]+$/.test(path) && entry.data.authorId === uid) {
        out.push({ id: path.split("/").pop(), path, data: { ...entry.data } });
      }
    }
    return out.slice(0, limit);
  };
  fs.listPostLikesByUser = async (uid, limit) => {
    const out = [];
    for (const [path, entry] of fs._docs.entries()) {
      if (/^posts\/[^/]+\/likes\/[^/]+$/.test(path) && entry.data.userId === uid) {
        out.push({ id: path.split("/").pop(), path, data: { ...entry.data } });
      }
    }
    return out.slice(0, limit);
  };
  fs.commitDeletes = async (paths) => {
    for (const p of paths) fs._docs.delete(p);
    return paths.length;
  };
  fs.deletePostLikeAndDecrementCount = async (postId, uid) => {
    const likePath = `posts/${postId}/likes/${uid}`;
    if (!fs._docs.delete(likePath)) return false;
    const post = fs._docs.get(`posts/${postId}`);
    if (post && typeof post.data.likesCount === "number" && post.data.likesCount > 0) {
      post.data.likesCount -= 1;
    }
    return true;
  };

  const nowSec = 1_800_000_000;
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "alice", authTime: nowSec - 30 }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    nowProvider: () => new Date(nowSec * 1000),
  });

  const makeReq = () =>
    new Request("https://worker.example.com/v1/account/cleanup", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer fresh_alice_token",
      },
      body: "{}",
    });

  // First pass deletes strictly Alice's references
  const res1 = await handler.fetch(makeReq(), makeEnv());
  assert.equal(res1.status, 200);
  const j1 = await res1.json();
  assert.equal(j1.ok, true);
  assert.equal(j1.hasMore, false);
  assert.deepEqual(j1.deleted, {
    inviteeInvitations: 1,
    eventComments: 1,
    postLikes: 2,
  });
  // Verify no UID or token leaked in response
  assert.ok(!JSON.stringify(j1).includes("alice"));
  assert.ok(!JSON.stringify(j1).includes("fresh_alice_token"));

  // Deleted references gone
  assert.equal(fs._docs.has("eventInvitations/ev1_alice"), false);
  assert.equal(fs._docs.has("events/ev1/comments/c_alice"), false);
  assert.equal(fs._docs.has("posts/p1/likes/alice"), false);
  assert.equal(fs._docs.has("posts/p_zero/likes/alice"), false);

  // likesCount decremented safely and never goes negative
  assert.equal(fs._docs.get("posts/p1").data.likesCount, 1);
  assert.equal(fs._docs.get("posts/p_zero").data.likesCount, 0);

  // Other users' content, conversations, and reports completely preserved
  assert.equal(fs._docs.has("eventInvitations/ev1_charlie"), true);
  assert.equal(fs._docs.has("events/ev1"), true);
  assert.equal(fs._docs.has("events/ev1/comments/c_bob"), true);
  assert.equal(fs._docs.has("posts/p1"), true);
  assert.equal(fs._docs.has("posts/p1/likes/bob"), true);
  assert.equal(fs._docs.has("conversations/dm_alice_bob"), true);
  assert.equal(fs._docs.has("conversations/dm_alice_bob/messages/m1"), true);
  assert.equal(fs._docs.has("reports/rep_1"), true);

  // Idempotent retry returns zeros cleanly
  const res2 = await handler.fetch(makeReq(), makeEnv());
  assert.equal(res2.status, 200);
  const j2 = await res2.json();
  assert.deepEqual(j2.deleted, {
    inviteeInvitations: 0,
    eventComments: 0,
    postLikes: 0,
  });
  assert.equal(j2.hasMore, false);
  assert.equal(fs._docs.get("posts/p1").data.likesCount, 1);
});

test("FirestoreRestClient commitDeletes rejects disallowed paths and list helpers enforce collection scoping", async () => {
  const rest = new FirestoreRestClient({
    projectId: PROJECT_ID,
    accessToken: "fake",
    fetchFn: async () => new Response("{}", { status: 200 }),
  });

  await assert.rejects(
    () => rest.commitDeletes(["users/bob"]),
    (err) => err && err.status === 400
  );
  await assert.rejects(
    () => rest.commitDeletes(["conversations/dm_1/messages/m1"]),
    (err) => err && err.status === 400
  );
  await assert.rejects(
    () => rest.commitDeletes(["reports/rep_1"]),
    (err) => err && err.status === 400
  );
  await assert.rejects(
    () => rest.deletePostLikeAndDecrementCount("../secret", "alice"),
    (err) => err && err.status === 400
  );
});

test("POST /v1/account/cleanup reports hasMore=true when batch limit reached", async () => {
  const fs = makeFakeFirestore();
  for (let i = 0; i < 25; i += 1) {
    fs._docs.set(`eventInvitations/ev_${i}_alice`, {
      data: {
        eventId: `ev_${i}`,
        hostId: "bob",
        inviteeId: "alice",
        status: "PENDING",
      },
    });
  }
  fs._docs.set("eventInvitations/ev_extra_alice", {
    data: {
      eventId: "ev_extra",
      hostId: "bob",
      inviteeId: "alice",
      status: "PENDING",
    },
  });

  fs.listEventInvitationsForInvitee = async (uid, limit) => {
    const out = [];
    for (const [path, entry] of fs._docs.entries()) {
      if (path.startsWith("eventInvitations/") && entry.data.inviteeId === uid) {
        out.push({ id: path.split("/").pop(), path, data: { ...entry.data } });
      }
    }
    return out.slice(0, limit);
  };
  fs.listEventCommentsByAuthor = async () => [];
  fs.listPostLikesByUser = async () => [];
  fs.commitDeletes = async (paths) => {
    for (const p of paths) fs._docs.delete(p);
    return paths.length;
  };
  fs.deletePostLikeAndDecrementCount = async () => false;

  const nowSec = 1_800_000_000;
  const handler = createWorkerHandler({
    verifyFirebaseIdToken: async () => ({ uid: "alice", authTime: nowSec - 10 }),
    getGoogleAccessToken: async () => "fake_oauth",
    createFirestore: () => fs,
    nowProvider: () => new Date(nowSec * 1000),
  });
  const makeReq = () =>
    new Request("https://worker.example.com/v1/account/cleanup", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer tok" },
      body: "{}",
    });

  const j1 = await (await handler.fetch(makeReq(), makeEnv())).json();
  assert.equal(j1.hasMore, true);
  assert.equal(j1.deleted.inviteeInvitations, 25);

  const j2 = await (await handler.fetch(makeReq(), makeEnv())).json();
  assert.equal(j2.hasMore, false);
  assert.equal(j2.deleted.inviteeInvitations, 1);
});

test("FirestoreRestClient never invokes fetch with a class instance receiver (Cloudflare Workers Illegal invocation regression)", async () => {
  let calls = 0;
  function strictFetch(url) {
    if (this !== undefined && this !== globalThis) {
      throw new TypeError("Illegal invocation: incorrect 'this' receiver");
    }
    calls += 1;
    assert.ok(String(url).includes("/users/alice/notificationPreferences/default"));
    return Promise.resolve(new Response("{}", { status: 404 }));
  }

  const rest = new FirestoreRestClient({
    projectId: PROJECT_ID,
    accessToken: "fake_oauth",
    fetchFn: strictFetch,
  });
  const doc = await rest.getNotificationPreferences("alice");
  assert.equal(doc, null);
  assert.equal(calls, 1);
});
