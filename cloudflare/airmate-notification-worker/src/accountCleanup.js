/**
 * Privileged, owner-scoped cross-collection cleanup for AirMate account deletion.
 *
 * Strictly cleans ONLY the three references that client Firestore rules cannot sweep directly:
 *   1. eventInvitations where inviteeId == authUid
 *   2. events/{eventId}/comments where authorId == authUid
 *   3. posts/{postId}/likes/{authUid} where userId == authUid (atomically adjusts likesCount)
 *
 * Security invariants:
 *   - Caller identity ALWAYS comes from a cryptographically verified Firebase ID token.
 *   - Enforces recent authentication (auth_time within 15 minutes).
 *   - Re-verifies ownership in code on every candidate document before deleting.
 *   - Bounded batch sizes keep invocations safely under Cloudflare Workers Free's 50-subrequest limit.
 *   - Preserves all other users' events, posts, comments, likes, conversations, and reports.
 */

export const MAX_CLEANUP_AUTH_AGE_SEC = 900; // 15 minutes
export const MAX_INVITES_PER_CALL = 25;
export const MAX_COMMENTS_PER_CALL = 25;
export const MAX_LIKES_PER_CALL = 10;

const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

export class AccountCleanupError extends Error {
  constructor(message, status = 400, errorCode = "CLEANUP_ERROR") {
    super(message);
    this.name = "AccountCleanupError";
    this.status = status;
    this.errorCode = errorCode;
  }
}

export function parseEventCommentPath(relativePath) {
  if (typeof relativePath !== "string") return null;
  const parts = relativePath.split("/");
  if (parts.length !== 4 || parts[0] !== "events" || parts[2] !== "comments") return null;
  if (!SAFE_ID_REGEX.test(parts[1]) || !SAFE_ID_REGEX.test(parts[3])) return null;
  return { eventId: parts[1], commentId: parts[3] };
}

export function parsePostLikePath(relativePath, expectedUid) {
  if (typeof relativePath !== "string") return null;
  const parts = relativePath.split("/");
  if (parts.length !== 4 || parts[0] !== "posts" || parts[2] !== "likes") return null;
  if (!SAFE_ID_REGEX.test(parts[1]) || !SAFE_ID_REGEX.test(parts[3])) return null;
  if (parts[3] !== expectedUid) return null;
  return { postId: parts[1], userId: parts[3] };
}

export async function handleAccountCleanup({
  authUid,
  authTime,
  nowSec,
  firestore,
}) {
  if (typeof authUid !== "string" || !SAFE_ID_REGEX.test(authUid)) {
    throw new AccountCleanupError("Unauthorized", 401, "INVALID_UID");
  }

  if (
    typeof authTime !== "number" ||
    !Number.isFinite(authTime) ||
    nowSec - authTime > MAX_CLEANUP_AUTH_AGE_SEC
  ) {
    throw new AccountCleanupError(
      "Recent sign-in verification is required before account cleanup",
      403,
      "RECENT_LOGIN_REQUIRED"
    );
  }

  // 1. Event invitations where inviteeId == authUid
  const inviteCandidates = await firestore.listEventInvitationsForInvitee(
    authUid,
    MAX_INVITES_PER_CALL
  );
  const invitePathsToDelete = inviteCandidates
    .filter((doc) => doc && SAFE_ID_REGEX.test(doc.id) && doc.data && doc.data.inviteeId === authUid)
    .map((doc) => `eventInvitations/${doc.id}`);

  // 2. Event comments authored by authUid on any event
  const commentCandidates = await firestore.listEventCommentsByAuthor(
    authUid,
    MAX_COMMENTS_PER_CALL
  );
  const commentPathsToDelete = commentCandidates
    .filter((doc) => {
      if (!doc || !doc.data || doc.data.authorId !== authUid) return false;
      return parseEventCommentPath(doc.path) !== null;
    })
    .map((doc) => doc.path);

  const batchDeletePaths = [...invitePathsToDelete, ...commentPathsToDelete];
  if (batchDeletePaths.length > 0) {
    await firestore.commitDeletes(batchDeletePaths);
  }

  // 3. Post likes created by authUid (atomic delete + likesCount adjustment when post exists)
  const likeCandidates = await firestore.listPostLikesByUser(authUid, MAX_LIKES_PER_CALL);
  let postLikesRemoved = 0;
  for (const doc of likeCandidates) {
    if (!doc || !doc.data || doc.data.userId !== authUid) continue;
    const parsed = parsePostLikePath(doc.path, authUid);
    if (!parsed) continue;
    const removed = await firestore.deletePostLikeAndDecrementCount(parsed.postId, authUid);
    if (removed) {
      postLikesRemoved += 1;
    }
  }

  const hasMore =
    inviteCandidates.length >= MAX_INVITES_PER_CALL ||
    commentCandidates.length >= MAX_COMMENTS_PER_CALL ||
    likeCandidates.length >= MAX_LIKES_PER_CALL;

  return {
    ok: true,
    hasMore,
    deleted: {
      inviteeInvitations: invitePathsToDelete.length,
      eventComments: commentPathsToDelete.length,
      postLikes: postLikesRemoved,
    },
  };
}
