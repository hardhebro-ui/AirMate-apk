"use strict";

const { isSafeId, parseStrictTimestampMs } = require("./config");

const DELETED_MEMBER_NAME = "Deleted member";

const CLEANUP_STAGES = Object.freeze([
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

const USER_SUBCOLLECTIONS = Object.freeze([
  "blockedUsers",
  "bookmarks",
  "fcmTokens",
  "notificationPreferences",
]);

// Explicitly protected collections: account deletion MUST NEVER delete documents inside these.
const PROTECTED_TOP_LEVEL_COLLECTIONS = Object.freeze(
  new Set([
    "conversations",
    "messages",
    "reports",
    "friendships",
    "notificationDeliveryLogs",
    "accountDeletionRequests",
    "emailOutbox",
    "maintenanceState",
  ])
);

const ALLOWED_DELETE_TOP_LEVEL = Object.freeze(
  new Set([
    "eventInvitations",
    "events",
    "posts",
    "activities",
    "eventMemories",
    "meetings",
    "notifications",
    "users",
    "userAvailability",
    "profileImages",
    "usernames",
    "publicProfiles",
    "eventBanners",
  ])
);

function assertAllowedDeletePath(relativePath) {
  if (typeof relativePath !== "string" || !relativePath.trim()) {
    throw new Error("EMPTY_DELETE_PATH");
  }
  const clean = relativePath.trim();
  if (clean.startsWith("/") || clean.includes("..") || clean.includes("//")) {
    throw new Error(`INVALID_DELETE_PATH:${clean}`);
  }
  const parts = clean.split("/");
  const top = parts[0];
  if (PROTECTED_TOP_LEVEL_COLLECTIONS.has(top) || !ALLOWED_DELETE_TOP_LEVEL.has(top)) {
    throw new Error(`PROTECTED_COLLECTION_DELETE_BLOCKED:${top}`);
  }
  // Never delete a top-level shared/non-empty document unless explicitly allowed shape.
  if (parts.length < 2) {
    throw new Error(`MALFORMED_DELETE_PATH:${clean}`);
  }
  return clean;
}

function parseEventCommentPath(relativePath) {
  if (typeof relativePath !== "string") return null;
  const parts = relativePath.split("/");
  if (parts.length !== 4 || parts[0] !== "events" || parts[2] !== "comments") return null;
  if (!isSafeId(parts[1]) || !isSafeId(parts[3])) return null;
  return { eventId: parts[1], commentId: parts[3] };
}

function parsePostLikePath(relativePath, expectedUid) {
  if (typeof relativePath !== "string") return null;
  const parts = relativePath.split("/");
  if (parts.length !== 4 || parts[0] !== "posts" || parts[2] !== "likes") return null;
  if (!isSafeId(parts[1]) || !isSafeId(parts[3])) return null;
  if (parts[3] !== expectedUid) return null;
  return { postId: parts[1], userId: parts[3] };
}

function createDocRefFromPath(db, relativePath) {
  const safePath = assertAllowedDeletePath(relativePath);
  return db.doc(safePath);
}

async function commitDeletes(db, paths) {
  const safePaths = paths.map(assertAllowedDeletePath);
  if (safePaths.length === 0) return 0;
  const batch = db.batch();
  for (const p of safePaths) {
    batch.delete(createDocRefFromPath(db, p));
  }
  await batch.commit();
  return safePaths.length;
}

function buildSharedEventAnonymizePatch(eventData, nowMs, deleteFieldValue) {
  const rawStatus =
    typeof eventData?.status === "string" && eventData.status.trim()
      ? eventData.status.trim().toUpperCase()
      : "ACTIVE";
  const patch = {
    hostName: DELETED_MEMBER_NAME,
    hasBanner: false,
    updatedAt: new Date(nowMs),
    hostPhotoUrl: deleteFieldValue(),
    bannerUrl: deleteFieldValue(),
  };

  const cancelledAtCheck = parseStrictTimestampMs(eventData?.cancelledAt);
  if (rawStatus === "ACTIVE") {
    patch.status = "CANCELLED";
    patch.cancelledAt = new Date(nowMs);
  } else if (rawStatus === "CANCELLED") {
    if (cancelledAtCheck.kind !== "VALID") {
      patch.cancelledAt = new Date(nowMs);
    }
  } else if (cancelledAtCheck.kind !== "MISSING") {
    patch.cancelledAt = deleteFieldValue();
  }

  return patch;
}

function hasVersionMismatch(expectedUpdateTime, currentSnap) {
  if (!expectedUpdateTime) return false;
  if (!currentSnap || !currentSnap.exists) return true;
  const actual = currentSnap.updateTime;
  if (!actual) return false;
  if (typeof actual === "string" && typeof expectedUpdateTime === "string") {
    return actual !== expectedUpdateTime;
  }
  if (typeof actual.isEqual === "function") {
    return !actual.isEqual(expectedUpdateTime);
  }
  if (typeof actual.toMillis === "function" && typeof expectedUpdateTime.toMillis === "function") {
    return actual.toMillis() !== expectedUpdateTime.toMillis();
  }
  return String(actual) !== String(expectedUpdateTime);
}

async function runWithConflictCheck(db, docRef, expectedUpdateTime, updater) {
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(docRef);
    if (!snap || !snap.exists) {
      return { updated: false, conflict: false, missing: true };
    }
    if (hasVersionMismatch(expectedUpdateTime, snap)) {
      return { updated: false, conflict: true };
    }
    const patch = updater(snap.data() || {});
    if (!patch) return { updated: false, conflict: false };
    tx.update(docRef, patch);
    return { updated: true, conflict: false };
  });
}

function buildCursorQuery(baseQuery, db, collectionName, docIdField, stageCursor) {
  let query = baseQuery.orderBy(docIdField, "asc");
  if (stageCursor && isSafeId(stageCursor)) {
    query = query.startAfter(db.collection(collectionName).doc(stageCursor));
  }
  return query;
}

function nextStageOf(stage) {
  const idx = CLEANUP_STAGES.indexOf(stage);
  return idx >= 0 && idx + 1 < CLEANUP_STAGES.length ? CLEANUP_STAGES[idx + 1] : "DONE";
}

function makeDefaultDeleteFieldValue() {
  return () => {
    const { FieldValue } = require("firebase-admin/firestore");
    return FieldValue.delete();
  };
}

function makeDefaultDocIdField() {
  const { FieldPath } = require("firebase-admin/firestore");
  return FieldPath.documentId();
}

/**
 * Executes one bounded step of the active cleanup stage for a claimed account.
 * Returns { stageAdvanced, nextStage, nextCursor, conflictErrorCode, delta, hasMoreWork }.
 * AUTH_USER strictly runs ONLY after all 13 Firestore cleanup stages finish.
 */
async function executeCleanupStageStep({
  stage,
  stageCursor = null,
  uid,
  db,
  auth,
  nowMs,
  deleteFieldValue = makeDefaultDeleteFieldValue(),
  docIdField = null,
  pageSizes = {},
}) {
  const delta = {};
  const getDocIdField = () => docIdField || makeDefaultDocIdField();
  const sizes = {
    invitations: pageSizes.invitations || 50,
    comments: pageSizes.comments || 50,
    likes: pageSizes.likes || 25,
    posts: pageSizes.posts || 15,
    activities: pageSizes.activities || 50,
    memories: pageSizes.memories || 50,
    events: pageSizes.events || 10,
    meetings: pageSizes.meetings || 20,
    friendships: pageSizes.friendships || 20,
    notifications: pageSizes.notifications || 50,
    subDocs: pageSizes.subDocs || 50,
    usernames: pageSizes.usernames || 20,
  };

  switch (stage) {
    case "INVITEE_INVITATIONS": {
      const snap = await db
        .collection("eventInvitations")
        .where("inviteeId", "==", uid)
        .limit(sizes.invitations)
        .get();
      const paths = snap.docs
        .filter((d) => d && isSafeId(d.id) && (d.data() || {}).inviteeId === uid)
        .map((d) => `eventInvitations/${d.id}`);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.inviteeInvitations = paths.length;
      }
      const more = snap.docs.length >= sizes.invitations;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "HOST_INVITATIONS": {
      const snap = await db
        .collection("eventInvitations")
        .where("hostId", "==", uid)
        .limit(sizes.invitations)
        .get();
      const paths = snap.docs
        .filter((d) => d && isSafeId(d.id) && (d.data() || {}).hostId === uid)
        .map((d) => `eventInvitations/${d.id}`);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.hostInvitations = paths.length;
      }
      const more = snap.docs.length >= sizes.invitations;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "EVENT_COMMENTS": {
      const snap = await db
        .collectionGroup("comments")
        .where("authorId", "==", uid)
        .limit(sizes.comments)
        .get();
      const paths = snap.docs
        .filter((d) => d && (d.data() || {}).authorId === uid && parseEventCommentPath(d.ref?.path) !== null)
        .map((d) => d.ref.path);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.eventComments = paths.length;
      }
      const more = snap.docs.length >= sizes.comments;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "POST_LIKES": {
      const snap = await db
        .collectionGroup("likes")
        .where("userId", "==", uid)
        .limit(sizes.likes)
        .get();
      let removed = 0;
      for (const d of snap.docs) {
        if (!d || (d.data() || {}).userId !== uid) continue;
        const parsed = parsePostLikePath(d.ref?.path, uid);
        if (!parsed) continue;
        const postRef = db.collection("posts").doc(parsed.postId);
        const likeRef = postRef.collection("likes").doc(uid);
        const didRemove = await db.runTransaction(async (tx) => {
          const [likeSnap, postSnap] = await Promise.all([tx.get(likeRef), tx.get(postRef)]);
          if (!likeSnap.exists) return false;
          tx.delete(likeRef);
          if (postSnap.exists) {
            const currentLikes = Number((postSnap.data() || {}).likesCount) || 0;
            tx.update(postRef, { likesCount: Math.max(0, currentLikes - 1) });
          }
          return true;
        });
        if (didRemove) removed += 1;
      }
      if (removed > 0) delta.postLikes = removed;
      const more = snap.docs.length >= sizes.likes;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "POSTS": {
      const snap = await db
        .collection("posts")
        .where("authorId", "==", uid)
        .limit(sizes.posts)
        .get();
      let deletedPosts = 0;
      let hasMore = false;
      for (const post of snap.docs) {
        if (!post || !isSafeId(post.id) || (post.data() || {}).authorId !== uid) continue;
        const likesSnap = await db.collection("posts").doc(post.id).collection("likes").limit(50).get();
        const likePaths = likesSnap.docs
          .filter((l) => l && isSafeId(l.id))
          .map((l) => `posts/${post.id}/likes/${l.id}`);
        if (likePaths.length > 0) await commitDeletes(db, likePaths);
        if (likesSnap.docs.length >= 50) {
          hasMore = true;
          break;
        }
        await commitDeletes(db, [`posts/${post.id}`]);
        deletedPosts += 1;
      }
      if (deletedPosts > 0) delta.posts = deletedPosts;
      const more = hasMore || snap.docs.length >= sizes.posts;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "ACTIVITIES": {
      const snap = await db
        .collection("activities")
        .where("creatorId", "==", uid)
        .limit(sizes.activities)
        .get();
      const paths = snap.docs
        .filter((d) => d && isSafeId(d.id) && (d.data() || {}).creatorId === uid)
        .map((d) => `activities/${d.id}`);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.activities = paths.length;
      }
      const more = snap.docs.length >= sizes.activities;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "EVENT_MEMORIES": {
      const snap = await db
        .collection("eventMemories")
        .where("authorId", "==", uid)
        .limit(sizes.memories)
        .get();
      const paths = snap.docs
        .filter((d) => d && isSafeId(d.id) && (d.data() || {}).authorId === uid)
        .map((d) => `eventMemories/${d.id}`);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.eventMemories = paths.length;
      }
      const more = snap.docs.length >= sizes.memories;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "HOSTED_EVENTS": {
      // Durable __name__ ASC cursor pagination prevents infinite loops on anonymized shared events.
      const baseQuery = db.collection("events").where("hostId", "==", uid);
      const snap = await buildCursorQuery(baseQuery, db, "events", getDocIdField(), stageCursor)
        .limit(sizes.events)
        .get();
      let soloDeleted = 0;
      let sharedAnonymized = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;

      for (const ev of snap.docs) {
        if (!ev || !isSafeId(ev.id)) continue;
        const evData = ev.data() || {};
        if (evData.hostId !== uid) {
          lastCursor = ev.id;
          continue;
        }
        const approvedSnap = await db
          .collection("events")
          .doc(ev.id)
          .collection("attendees")
          .where("status", "==", "APPROVED")
          .limit(2)
          .get();
        const hasOtherApproved = approvedSnap.docs.some((a) => a && a.id !== uid);
        const isShared = (Number(evData.attendeeCount) || 0) > 1 || hasOtherApproved;

        if (isShared) {
          await commitDeletes(db, [`eventBanners/${ev.id}`]);
          const res = await runWithConflictCheck(
            db,
            db.collection("events").doc(ev.id),
            ev.updateTime || null,
            (latest) => buildSharedEventAnonymizePatch(latest, nowMs, deleteFieldValue)
          );
          if (res.conflict) {
            hasMore = true;
            conflictErrorCode = "EVENT_ANONYMIZE_CONFLICT";
            break;
          }
          if (res.updated) sharedAnonymized += 1;
          lastCursor = ev.id;
        } else {
          const [attSnap, comSnap, invSnap] = await Promise.all([
            db.collection("events").doc(ev.id).collection("attendees").limit(50).get(),
            db.collection("events").doc(ev.id).collection("comments").limit(50).get(),
            db.collection("eventInvitations").where("eventId", "==", ev.id).limit(50).get(),
          ]);
          const childPaths = [
            ...attSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `events/${ev.id}/attendees/${d.id}`),
            ...comSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `events/${ev.id}/comments/${d.id}`),
            ...invSnap.docs.filter((d) => isSafeId(d.id)).map((d) => `eventInvitations/${d.id}`),
          ];
          if (childPaths.length > 0) await commitDeletes(db, childPaths);
          if (attSnap.docs.length >= 50 || comSnap.docs.length >= 50 || invSnap.docs.length >= 50) {
            hasMore = true;
            break;
          }
          await commitDeletes(db, [`eventBanners/${ev.id}`, `events/${ev.id}`]);
          soloDeleted += 1;
          lastCursor = ev.id;
        }
      }

      if (soloDeleted > 0) delta.soloEventsDeleted = soloDeleted;
      if (sharedAnonymized > 0) delta.sharedEventsAnonymized = sharedAnonymized;
      const more = hasMore || snap.docs.length >= sizes.events;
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
      const baseQuery = db.collection("meetings").where("participantUids", "array-contains", uid);
      const snap = await buildCursorQuery(baseQuery, db, "meetings", getDocIdField(), stageCursor)
        .limit(sizes.meetings)
        .get();
      let updatedCount = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;
      const nowDate = new Date(nowMs);

      for (const m of snap.docs) {
        if (!m || !isSafeId(m.id)) continue;
        const data = m.data() || {};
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

        if (status === "PENDING" && data.requesterId === uid) {
          await commitDeletes(db, [`meetings/${m.id}`]);
          updatedCount += 1;
          lastCursor = m.id;
        } else if (status === "PENDING" && data.hostId === uid) {
          const res = await runWithConflictCheck(
            db,
            db.collection("meetings").doc(m.id),
            m.updateTime || null,
            () => ({ ...identityPatch, status: "DECLINED", updatedAt: nowDate })
          );
          if (res.conflict) {
            hasMore = true;
            conflictErrorCode = "MEETING_UPDATE_CONFLICT";
            break;
          }
          if (res.updated) updatedCount += 1;
          lastCursor = m.id;
        } else if (status === "ACCEPTED" || status === "IN_PROGRESS") {
          const res = await runWithConflictCheck(
            db,
            db.collection("meetings").doc(m.id),
            m.updateTime || null,
            () => ({ ...identityPatch, status: "CANCELLED", updatedAt: nowDate })
          );
          if (res.conflict) {
            hasMore = true;
            conflictErrorCode = "MEETING_UPDATE_CONFLICT";
            break;
          }
          if (res.updated) updatedCount += 1;
          lastCursor = m.id;
        } else if (needsNameScrub) {
          const res = await runWithConflictCheck(
            db,
            db.collection("meetings").doc(m.id),
            m.updateTime || null,
            () => ({ ...identityPatch, updatedAt: nowDate })
          );
          if (res.conflict) {
            hasMore = true;
            conflictErrorCode = "MEETING_SCRUB_CONFLICT";
            break;
          }
          if (res.updated) updatedCount += 1;
          lastCursor = m.id;
        } else {
          lastCursor = m.id;
        }
      }

      if (updatedCount > 0) delta.meetingsUpdatedOrDeleted = updatedCount;
      const more = hasMore || snap.docs.length >= sizes.meetings;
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
      // Preserve verified friendship docs & UIDs while scrubbing deleted user's cached display name.
      const baseQuery = db.collection("friendships").where("participantUids", "array-contains", uid);
      const snap = await buildCursorQuery(baseQuery, db, "friendships", getDocIdField(), stageCursor)
        .limit(sizes.friendships)
        .get();
      let scrubbed = 0;
      let lastCursor = stageCursor;
      let hasMore = false;
      let conflictErrorCode = null;
      const nowDate = new Date(nowMs);

      for (const fr of snap.docs) {
        if (!fr || !isSafeId(fr.id)) continue;
        const data = fr.data() || {};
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
        if (Object.keys(patch).length > 0) {
          const res = await runWithConflictCheck(
            db,
            db.collection("friendships").doc(fr.id),
            fr.updateTime || null,
            () => ({ ...patch, updatedAt: nowDate })
          );
          if (res.conflict) {
            hasMore = true;
            conflictErrorCode = "FRIENDSHIP_SCRUB_CONFLICT";
            break;
          }
          if (res.updated) scrubbed += 1;
        }
        lastCursor = fr.id;
      }

      if (scrubbed > 0) delta.friendshipsScrubbed = scrubbed;
      const more = hasMore || snap.docs.length >= sizes.friendships;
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
      const snap = await db
        .collection("notifications")
        .where("userId", "==", uid)
        .limit(sizes.notifications)
        .get();
      const paths = snap.docs
        .filter((d) => d && isSafeId(d.id) && (d.data() || {}).userId === uid)
        .map((d) => `notifications/${d.id}`);
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.notifications = paths.length;
      }
      const more = snap.docs.length >= sizes.notifications;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "USER_SUBCOLLECTIONS": {
      const paths = [];
      let more = false;
      for (const sub of USER_SUBCOLLECTIONS) {
        const snap = await db.collection("users").doc(uid).collection(sub).limit(sizes.subDocs).get();
        for (const d of snap.docs) {
          if (d && isSafeId(d.id)) paths.push(`users/${uid}/${sub}/${d.id}`);
        }
        if (snap.docs.length >= sizes.subDocs) more = true;
      }
      if (paths.length > 0) {
        await commitDeletes(db, paths);
        delta.userSubDocs = paths.length;
      }
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "USER_SINGLETONS": {
      const usernamesSnap = await db
        .collection("usernames")
        .where("userId", "==", uid)
        .limit(sizes.usernames)
        .get();
      const usernamePaths = usernamesSnap.docs
        .filter((d) => d && d.id && (d.data() || {}).userId === uid)
        .map((d) => `usernames/${d.id}`);
      const singletonPaths = [
        `userAvailability/${uid}`,
        `profileImages/${uid}`,
        ...usernamePaths,
        `publicProfiles/${uid}`,
        `users/${uid}`,
      ];
      await commitDeletes(db, singletonPaths);
      delta.userSingletons = singletonPaths.length;
      const more = usernamesSnap.docs.length >= sizes.usernames;
      return { stageAdvanced: !more, nextStage: more ? stage : nextStageOf(stage), nextCursor: null, delta, hasMoreWork: more };
    }

    case "AUTH_USER": {
      if (!auth || typeof auth.deleteUser !== "function") {
        const err = new Error("Firebase Admin Auth client is not configured.");
        err.errorCode = "AUTH_ADMIN_NOT_CONFIGURED";
        err.status = 503;
        err.retryable = true;
        throw err;
      }
      try {
        await auth.deleteUser(uid);
      } catch (err) {
        const code = String((err && (err.code || err.errorCode)) || "");
        if (code !== "auth/user-not-found") {
          throw err;
        }
      }
      return { stageAdvanced: true, nextStage: "DONE", nextCursor: null, delta, hasMoreWork: false };
    }

    case "DONE":
    default:
      return { stageAdvanced: true, nextStage: "DONE", nextCursor: null, delta, hasMoreWork: false };
  }
}

module.exports = {
  DELETED_MEMBER_NAME,
  CLEANUP_STAGES,
  USER_SUBCOLLECTIONS,
  PROTECTED_TOP_LEVEL_COLLECTIONS,
  ALLOWED_DELETE_TOP_LEVEL,
  assertAllowedDeletePath,
  parseEventCommentPath,
  parsePostLikePath,
  buildSharedEventAnonymizePatch,
  executeCleanupStageStep,
};
