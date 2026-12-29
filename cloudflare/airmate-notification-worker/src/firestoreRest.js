/**
 * Strict, allowlisted Firestore REST API client for Cloudflare Workers.
 * Uses only fixed AirMate collection paths — NEVER exposes arbitrary document reads/writes.
 */

const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

export function assertSafeId(value, label = "document ID") {
  if (typeof value !== "string" || !SAFE_ID_REGEX.test(value)) {
    const err = new Error(`Invalid ${label}`);
    err.status = 400;
    throw err;
  }
  return value;
}

export function encodeFirestoreValue(value) {
  if (value === null || value === undefined) return { nullValue: null };
  if (value instanceof Date) return { timestampValue: value.toISOString() };
  if (typeof value === "boolean") return { booleanValue: value };
  if (typeof value === "number") {
    if (Number.isInteger(value)) return { integerValue: String(value) };
    return { doubleValue: value };
  }
  if (typeof value === "string") return { stringValue: value };
  if (Array.isArray(value)) {
    return { arrayValue: { values: value.map(encodeFirestoreValue) } };
  }
  if (typeof value === "object") {
    const fields = {};
    for (const [k, v] of Object.entries(value)) {
      if (v !== undefined) {
        fields[k] = encodeFirestoreValue(v);
      }
    }
    return { mapValue: { fields } };
  }
  return { stringValue: String(value) };
}

export function encodeFirestoreFields(obj) {
  const fields = {};
  for (const [k, v] of Object.entries(obj || {})) {
    if (v !== undefined) {
      fields[k] = encodeFirestoreValue(v);
    }
  }
  return fields;
}

export function decodeFirestoreValue(val) {
  if (!val || typeof val !== "object") return null;
  if ("nullValue" in val) return null;
  if ("booleanValue" in val) return Boolean(val.booleanValue);
  if ("integerValue" in val) return Number(val.integerValue);
  if ("doubleValue" in val) return Number(val.doubleValue);
  if ("stringValue" in val) return val.stringValue;
  if ("timestampValue" in val) return val.timestampValue;
  if ("arrayValue" in val) {
    const vals = val.arrayValue && Array.isArray(val.arrayValue.values) ? val.arrayValue.values : [];
    return vals.map(decodeFirestoreValue);
  }
  if ("mapValue" in val) {
    return decodeFirestoreFields(val.mapValue && val.mapValue.fields);
  }
  return null;
}

export function decodeFirestoreFields(fields) {
  const out = {};
  if (!fields || typeof fields !== "object") return out;
  for (const [k, v] of Object.entries(fields)) {
    out[k] = decodeFirestoreValue(v);
  }
  return out;
}

function docIdFromName(name) {
  if (typeof name !== "string") return "";
  const idx = name.lastIndexOf("/");
  return idx >= 0 ? name.slice(idx + 1) : name;
}

async function extractSafeGoogleErrorCode(res) {
  try {
    const json = await res.json();
    const status = json && json.error && typeof json.error.status === "string"
      ? json.error.status.replace(/[^A-Z0-9_]/gi, "_").slice(0, 48)
      : "";
    if (status) return status;
  } catch {
    // Non-JSON error body
  }
  return `HTTP_${res.status}`;
}

export class FirestoreRestClient {
  constructor({ projectId, databaseId = "(default)", accessToken, fetchFn = fetch }) {
    if (!projectId) throw new Error("Missing FIREBASE_PROJECT_ID");
    if (!accessToken) throw new Error("Missing Google OAuth access token");
    this.projectId = projectId;
    this.databaseId = databaseId || "(default)";
    this.accessToken = accessToken;
    // Wrap fetchFn so Cloudflare Workers' native fetch is never called with `this === FirestoreRestClient`
    // (which throws TypeError: Illegal invocation in workerd).
    this.fetchFn = (url, init) => fetchFn(url, init);
    this.baseUrl = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(
      this.projectId
    )}/databases/${encodeURIComponent(this.databaseId)}/documents`;
  }

  _headers() {
    return {
      Authorization: `Bearer ${this.accessToken}`,
      "Content-Type": "application/json",
    };
  }

  async _getDoc(relativePath) {
    const res = await this.fetchFn(`${this.baseUrl}/${relativePath}`, {
      method: "GET",
      headers: this._headers(),
    });
    if (res.status === 404) return null;
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore read failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    const json = await res.json();
    return {
      id: docIdFromName(json.name),
      data: decodeFirestoreFields(json.fields),
      updateTime: json.updateTime || null,
    };
  }

  async _createDocAtomic(collectionPath, docId, payload) {
    const safeId = assertSafeId(docId, "document ID");
    const url = `${this.baseUrl}/${collectionPath}?documentId=${encodeURIComponent(safeId)}`;
    const res = await this.fetchFn(url, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify({ fields: encodeFirestoreFields(payload) }),
    });
    if (res.status === 409) {
      return { created: false, conflict: true };
    }
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore create failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    const json = await res.json();
    return {
      created: true,
      conflict: false,
      id: docIdFromName(json.name),
      updateTime: json.updateTime || null,
    };
  }

  async _patchDoc(relativePath, fieldsObj, updateTimePrecondition = null) {
    const maskParams = Object.keys(fieldsObj)
      .map((k) => `updateMask.fieldPaths=${encodeURIComponent(k)}`)
      .join("&");
    const preconditionParam = updateTimePrecondition
      ? `&currentDocument.updateTime=${encodeURIComponent(updateTimePrecondition)}`
      : "";
    const url = `${this.baseUrl}/${relativePath}?${maskParams}${preconditionParam}`;
    const res = await this.fetchFn(url, {
      method: "PATCH",
      headers: this._headers(),
      body: JSON.stringify({ fields: encodeFirestoreFields(fieldsObj) }),
    });
    if (res.status === 409 || res.status === 412 || res.status === 400) {
      if (updateTimePrecondition) {
        return { updated: false, conflict: true };
      }
    }
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore patch failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    return { updated: true, conflict: false };
  }

  async _deleteDoc(relativePath) {
    const res = await this.fetchFn(`${this.baseUrl}/${relativePath}`, {
      method: "DELETE",
      headers: this._headers(),
    });
    if (res.status === 404) return false;
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore delete failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    return true;
  }

  // --- Allowlisted read helpers (fixed paths only) ---

  getConversation(conversationId) {
    return this._getDoc(`conversations/${assertSafeId(conversationId, "conversationId")}`);
  }

  getMessage(conversationId, messageId) {
    return this._getDoc(
      `conversations/${assertSafeId(conversationId, "conversationId")}/messages/${assertSafeId(
        messageId,
        "messageId"
      )}`
    );
  }

  getEvent(eventId) {
    return this._getDoc(`events/${assertSafeId(eventId, "eventId")}`);
  }

  getEventAttendee(eventId, userId) {
    return this._getDoc(
      `events/${assertSafeId(eventId, "eventId")}/attendees/${assertSafeId(userId, "userId")}`
    );
  }

  getEventComment(eventId, commentId) {
    return this._getDoc(
      `events/${assertSafeId(eventId, "eventId")}/comments/${assertSafeId(commentId, "commentId")}`
    );
  }

  getEventInvitation(invitationId) {
    return this._getDoc(`eventInvitations/${assertSafeId(invitationId, "invitationId")}`);
  }

  async listApprovedEventAttendees(eventId, limit = 15) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 15), 25);
    const url = `${this.baseUrl}/events/${safeEventId}:runQuery`;
    const body = {
      structuredQuery: {
        from: [{ collectionId: "attendees" }],
        where: {
          fieldFilter: {
            field: { fieldPath: "status" },
            op: "EQUAL",
            value: { stringValue: "APPROVED" },
          },
        },
        limit: safeLimit,
      },
    };
    const res = await this.fetchFn(url, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify(body),
    });
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore attendee query failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    const rows = await res.json();
    if (!Array.isArray(rows)) return [];
    const results = [];
    for (const row of rows) {
      if (row && row.document) {
        results.push({
          id: docIdFromName(row.document.name),
          data: decodeFirestoreFields(row.document.fields),
        });
      }
    }
    return results;
  }

  getMeeting(meetingId) {
    return this._getDoc(`meetings/${assertSafeId(meetingId, "meetingId")}`);
  }

  getFriendship(friendshipId) {
    return this._getDoc(`friendships/${assertSafeId(friendshipId, "friendshipId")}`);
  }

  getPost(postId) {
    return this._getDoc(`posts/${assertSafeId(postId, "postId")}`);
  }

  getPostLike(postId, userId) {
    return this._getDoc(
      `posts/${assertSafeId(postId, "postId")}/likes/${assertSafeId(userId, "userId")}`
    );
  }

  getReport(reportId) {
    return this._getDoc(`reports/${assertSafeId(reportId, "reportId")}`);
  }

  getPublicProfile(userId) {
    return this._getDoc(`publicProfiles/${assertSafeId(userId, "userId")}`);
  }

  getUserBlock(blockerUid, blockedUid) {
    return this._getDoc(
      `users/${assertSafeId(blockerUid, "blockerUid")}/blockedUsers/${assertSafeId(
        blockedUid,
        "blockedUid"
      )}`
    );
  }

  getNotificationPreferences(userId) {
    return this._getDoc(
      `users/${assertSafeId(userId, "userId")}/notificationPreferences/default`
    );
  }

  async listFcmTokens(userId, maxTokens = 10) {
    const safeUid = assertSafeId(userId, "userId");
    const safeLimit = Math.min(Math.max(1, Number(maxTokens) || 10), 20);
    const res = await this.fetchFn(
      `${this.baseUrl}/users/${safeUid}/fcmTokens?pageSize=${safeLimit}`,
      {
        method: "GET",
        headers: this._headers(),
      }
    );
    if (res.status === 404) return [];
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore token list failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    const json = await res.json();
    const docs = Array.isArray(json.documents) ? json.documents : [];
    return docs.map((d) => ({
      id: docIdFromName(d.name),
      data: decodeFirestoreFields(d.fields),
    }));
  }

  deleteFcmToken(userId, tokenDocId) {
    return this._deleteDoc(
      `users/${assertSafeId(userId, "userId")}/fcmTokens/${assertSafeId(tokenDocId, "tokenDocId")}`
    );
  }

  // --- Allowlisted write helpers (notifications & delivery logs only) ---

  getDeliveryLog(dedupeKey) {
    return this._getDoc(`notificationDeliveryLogs/${assertSafeId(dedupeKey, "dedupeKey")}`);
  }

  createDeliveryLogAtomic(dedupeKey, payload) {
    return this._createDocAtomic("notificationDeliveryLogs", dedupeKey, payload);
  }

  patchDeliveryLog(dedupeKey, fieldsObj, updateTimePrecondition = null) {
    return this._patchDoc(
      `notificationDeliveryLogs/${assertSafeId(dedupeKey, "dedupeKey")}`,
      fieldsObj,
      updateTimePrecondition
    );
  }

  createNotificationAtomic(dedupeKey, record) {
    return this._createDocAtomic("notifications", dedupeKey, record);
  }

  // --- Allowlisted account-cleanup helpers (fixed paths & owner-scoped filters only) ---

  _relativePathFromName(name) {
    if (typeof name !== "string") return "";
    const marker = "/documents/";
    const idx = name.indexOf(marker);
    return idx >= 0 ? name.slice(idx + marker.length) : "";
  }

  async _runQuery(parentRelativePath, structuredQuery) {
    const base = parentRelativePath ? `${this.baseUrl}/${parentRelativePath}` : this.baseUrl;
    const res = await this.fetchFn(`${base}:runQuery`, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify({ structuredQuery }),
    });
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore query failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    const rows = await res.json();
    if (!Array.isArray(rows)) return [];
    const results = [];
    for (const row of rows) {
      if (row && row.document) {
        results.push({
          id: docIdFromName(row.document.name),
          path: this._relativePathFromName(row.document.name),
          data: decodeFirestoreFields(row.document.fields),
        });
      }
    }
    return results;
  }

  listEventInvitationsForInvitee(inviteeId, limit = 25) {
    const safeUid = assertSafeId(inviteeId, "inviteeId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 25), 50);
    return this._runQuery("", {
      from: [{ collectionId: "eventInvitations" }],
      where: {
        fieldFilter: {
          field: { fieldPath: "inviteeId" },
          op: "EQUAL",
          value: { stringValue: safeUid },
        },
      },
      limit: safeLimit,
    });
  }

  listEventCommentsByAuthor(authorId, limit = 25) {
    const safeUid = assertSafeId(authorId, "authorId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 25), 50);
    return this._runQuery("", {
      from: [{ collectionId: "comments", allDescendants: true }],
      where: {
        fieldFilter: {
          field: { fieldPath: "authorId" },
          op: "EQUAL",
          value: { stringValue: safeUid },
        },
      },
      limit: safeLimit,
    });
  }

  listPostLikesByUser(userId, limit = 10) {
    const safeUid = assertSafeId(userId, "userId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 10), 25);
    return this._runQuery("", {
      from: [{ collectionId: "likes", allDescendants: true }],
      where: {
        fieldFilter: {
          field: { fieldPath: "userId" },
          op: "EQUAL",
          value: { stringValue: safeUid },
        },
      },
      limit: safeLimit,
    });
  }

  async commitDeletes(relativePaths) {
    if (!Array.isArray(relativePaths) || relativePaths.length === 0) return 0;
    const allowedPathRegex =
      /^(eventInvitations\/[a-zA-Z0-9_-]{1,128}|events\/[a-zA-Z0-9_-]{1,128}\/comments\/[a-zA-Z0-9_-]{1,128})$/;
    for (const relPath of relativePaths) {
      if (typeof relPath !== "string" || !allowedPathRegex.test(relPath)) {
        const err = new Error("Disallowed document path for batch delete");
        err.status = 400;
        throw err;
      }
    }
    const writes = relativePaths.map((relPath) => ({
      delete: `projects/${this.projectId}/databases/${this.databaseId}/documents/${relPath}`,
    }));
    const commitUrl = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(
      this.projectId
    )}/databases/${encodeURIComponent(this.databaseId)}/documents:commit`;
    const res = await this.fetchFn(commitUrl, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify({ writes }),
    });
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore batch delete failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    return writes.length;
  }

  async deletePostLikeAndDecrementCount(postId, userId) {
    const safePostId = assertSafeId(postId, "postId");
    const safeUid = assertSafeId(userId, "userId");
    const docRoot = `projects/${this.projectId}/databases/${this.databaseId}/documents`;
    const likeName = `${docRoot}/posts/${safePostId}/likes/${safeUid}`;
    const postDoc = await this.getPost(safePostId);
    const shouldDecrement =
      postDoc !== null &&
      typeof postDoc.data.likesCount === "number" &&
      postDoc.data.likesCount > 0;

    const writes = [
      {
        delete: likeName,
        currentDocument: { exists: true },
      },
    ];
    if (shouldDecrement) {
      writes.push({
        transform: {
          document: `${docRoot}/posts/${safePostId}`,
          fieldTransforms: [
            {
              fieldPath: "likesCount",
              increment: { integerValue: "-1" },
            },
          ],
        },
      });
    }

    const commitUrl = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(
      this.projectId
    )}/databases/${encodeURIComponent(this.databaseId)}/documents:commit`;
    const res = await this.fetchFn(commitUrl, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify({ writes }),
    });
    // Concurrent delete / already absent -> treat as idempotent no-op.
    if (res.status === 404 || res.status === 400 || res.status === 409 || res.status === 412) {
      return false;
    }
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore like cleanup failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    return true;
  }

  // --- Allowlisted cancelled-event retention cleanup helpers (fixed paths only) ---

  getMaintenanceState(stateId) {
    if (stateId !== "cancelledEventCleanup") {
      const err = new Error("Disallowed maintenance state ID");
      err.status = 400;
      throw err;
    }
    return this._getDoc(`maintenanceState/${stateId}`);
  }

  createMaintenanceStateAtomic(stateId, payload) {
    if (stateId !== "cancelledEventCleanup") {
      const err = new Error("Disallowed maintenance state ID");
      err.status = 400;
      throw err;
    }
    return this._createDocAtomic("maintenanceState", stateId, payload);
  }

  patchMaintenanceState(stateId, fieldsObj, updateTimePrecondition = null) {
    if (stateId !== "cancelledEventCleanup") {
      const err = new Error("Disallowed maintenance state ID");
      err.status = 400;
      throw err;
    }
    return this._patchDoc(`maintenanceState/${stateId}`, fieldsObj, updateTimePrecondition);
  }

  listCancelledEventsBeforeCutoff(cutoffIso, limit = 5, cursor = null) {
    const safeLimit = Math.min(Math.max(1, Number(limit) || 5), 10);
    const structuredQuery = {
      from: [{ collectionId: "events" }],
      where: {
        compositeFilter: {
          op: "AND",
          filters: [
            {
              fieldFilter: {
                field: { fieldPath: "status" },
                op: "EQUAL",
                value: { stringValue: "CANCELLED" },
              },
            },
            {
              fieldFilter: {
                field: { fieldPath: "cancelledAt" },
                op: "LESS_THAN_OR_EQUAL",
                value: { timestampValue: cutoffIso },
              },
            },
          ],
        },
      },
      orderBy: [
        { field: { fieldPath: "cancelledAt" }, direction: "ASCENDING" },
        { field: { fieldPath: "__name__" }, direction: "ASCENDING" },
      ],
      limit: safeLimit,
    };

    if (cursor && cursor.cancelledAt && cursor.id) {
      const safeCursorId = assertSafeId(cursor.id, "cursor eventId");
      structuredQuery.startAt = {
        before: false,
        values: [
          { timestampValue: cursor.cancelledAt },
          {
            referenceValue: `projects/${this.projectId}/databases/${this.databaseId}/documents/events/${safeCursorId}`,
          },
        ],
      };
    }

    return this._runQuery("", structuredQuery);
  }

  listCancelledEventsPage(limit = 10) {
    const safeLimit = Math.min(Math.max(1, Number(limit) || 10), 25);
    return this._runQuery("", {
      from: [{ collectionId: "events" }],
      where: {
        fieldFilter: {
          field: { fieldPath: "status" },
          op: "EQUAL",
          value: { stringValue: "CANCELLED" },
        },
      },
      limit: safeLimit,
    });
  }

  listEventAttendeesPage(eventId, limit = 20) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 20), 30);
    return this._runQuery(`events/${safeEventId}`, {
      from: [{ collectionId: "attendees" }],
      limit: safeLimit,
    });
  }

  listEventCommentsPage(eventId, limit = 20) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 20), 30);
    return this._runQuery(`events/${safeEventId}`, {
      from: [{ collectionId: "comments" }],
      limit: safeLimit,
    });
  }

  listEventMemoriesByEventId(eventId, limit = 20) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 20), 30);
    return this._runQuery("", {
      from: [{ collectionId: "eventMemories" }],
      where: {
        fieldFilter: {
          field: { fieldPath: "eventId" },
          op: "EQUAL",
          value: { stringValue: safeEventId },
        },
      },
      limit: safeLimit,
    });
  }

  listEventInvitationsByEventId(eventId, limit = 20) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 20), 30);
    return this._runQuery("", {
      from: [{ collectionId: "eventInvitations" }],
      where: {
        fieldFilter: {
          field: { fieldPath: "eventId" },
          op: "EQUAL",
          value: { stringValue: safeEventId },
        },
      },
      limit: safeLimit,
    });
  }

  listEventNotificationsByEventId(eventId, limit = 20) {
    const safeEventId = assertSafeId(eventId, "eventId");
    const safeLimit = Math.min(Math.max(1, Number(limit) || 20), 30);
    return this._runQuery("", {
      from: [{ collectionId: "notifications" }],
      where: {
        compositeFilter: {
          op: "AND",
          filters: [
            {
              fieldFilter: {
                field: { fieldPath: "targetType" },
                op: "EQUAL",
                value: { stringValue: "EVENT" },
              },
            },
            {
              fieldFilter: {
                field: { fieldPath: "targetId" },
                op: "EQUAL",
                value: { stringValue: safeEventId },
              },
            },
          ],
        },
      },
      limit: safeLimit,
    });
  }

  deleteEventBanner(eventId) {
    return this._deleteDoc(`eventBanners/${assertSafeId(eventId, "eventId")}`);
  }

  deleteEventDoc(eventId) {
    return this._deleteDoc(`events/${assertSafeId(eventId, "eventId")}`);
  }

  /**
   * Batch deletes ONLY allowlisted child documents belonging to cancelled events.
   * Strictly forbids reports, users, publicProfiles, conversations, meetings, friendships,
   * posts, activities, and parent events/{eventId} documents.
   */
  async commitEventCleanupDeletes(relativePaths) {
    if (!Array.isArray(relativePaths) || relativePaths.length === 0) return 0;
    const allowedChildRegex =
      /^(events\/[a-zA-Z0-9_-]{1,128}\/(attendees|comments)\/[a-zA-Z0-9_-]{1,128}|eventMemories\/[a-zA-Z0-9_-]{1,128}|eventInvitations\/[a-zA-Z0-9_-]{1,128}|notifications\/[a-zA-Z0-9_-]{1,128})$/;
    for (const relPath of relativePaths) {
      if (typeof relPath !== "string" || !allowedChildRegex.test(relPath)) {
        const err = new Error("Disallowed document path for event cleanup batch delete");
        err.status = 400;
        throw err;
      }
    }
    const writes = relativePaths.map((relPath) => ({
      delete: `projects/${this.projectId}/databases/${this.databaseId}/documents/${relPath}`,
    }));
    const commitUrl = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(
      this.projectId
    )}/databases/${encodeURIComponent(this.databaseId)}/documents:commit`;
    const res = await this.fetchFn(commitUrl, {
      method: "POST",
      headers: this._headers(),
      body: JSON.stringify({ writes }),
    });
    if (!res.ok) {
      const errorCode = await extractSafeGoogleErrorCode(res);
      const err = new Error(`Firestore event cleanup batch delete failed (HTTP ${res.status}, ${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }
    return writes.length;
  }
}
