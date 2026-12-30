/**
 * Server-side Firebase Auth admin helpers using Identity Toolkit REST API.
 * Compatible with Cloudflare Workers Free (WebCrypto OAuth via googleOAuth.js, no Node SDK).
 *
 * Requires the service account to have Identity Toolkit Admin / Firebase Auth Admin permissions
 * (e.g. roles/firebaseauth.admin) when executing auth lookup or permanent auth deletion.
 */

import { getGoogleAccessToken } from "./googleOAuth.js";

export const IDENTITY_TOOLKIT_SCOPES = [
  "https://www.googleapis.com/auth/identitytoolkit",
];

const SAFE_UID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

function assertSafeUid(uid) {
  if (typeof uid !== "string" || !SAFE_UID_REGEX.test(uid)) {
    const err = new Error("Invalid Firebase UID");
    err.status = 400;
    err.errorCode = "INVALID_UID";
    throw err;
  }
  return uid;
}

async function parseIdentityToolkitError(res) {
  try {
    const json = await res.json();
    const message =
      json && json.error && typeof json.error.message === "string"
        ? json.error.message.trim()
        : "";
    if (message) {
      return message.replace(/[^A-Z0-9_:]/gi, "_").slice(0, 64);
    }
  } catch {
    // Non-JSON error body
  }
  return `HTTP_${res.status}`;
}

export class FirebaseAdminAuthClient {
  constructor({ projectId, serviceAccountJson, fetchFn = fetch, nowProvider = () => new Date() }) {
    if (!projectId) throw new Error("Missing FIREBASE_PROJECT_ID");
    this.projectId = projectId;
    this.serviceAccountJson = serviceAccountJson;
    // Wrap fetchFn to avoid workerd Illegal invocation when called via `this.fetchFn`.
    this.fetchFn = (url, init) => fetchFn(url, init);
    this.nowProvider = nowProvider;
    this.baseUrl = `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(
      this.projectId
    )}`;
  }

  async _getAuthAccessToken() {
    return getGoogleAccessToken({
      serviceAccountJson: this.serviceAccountJson,
      scopes: IDENTITY_TOOLKIT_SCOPES,
      fetchFn: this.fetchFn,
      nowMs: this.nowProvider().getTime(),
    });
  }

  /**
   * Authoritatively looks up a Firebase Auth user by UID.
   * Returns { uid, email, emailVerified, disabled } or null if user does not exist.
   */
  async lookupAuthUser(uid) {
    const safeUid = assertSafeUid(uid);
    const accessToken = await this._getAuthAccessToken();
    const res = await this.fetchFn(`${this.baseUrl}/accounts:lookup`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ localId: [safeUid] }),
    });

    if (!res.ok) {
      const errorCode = await parseIdentityToolkitError(res);
      const err = new Error(`Firebase Auth lookup failed (${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }

    const json = await res.json();
    const users = Array.isArray(json && json.users) ? json.users : [];
    const user = users.find((u) => u && u.localId === safeUid);
    if (!user) return null;

    const rawEmail = typeof user.email === "string" ? user.email.trim().toLowerCase() : "";
    const email = rawEmail && rawEmail.includes("@") && rawEmail.length <= 254 ? rawEmail : null;
    return {
      uid: safeUid,
      email,
      emailVerified: Boolean(user.emailVerified),
      disabled: Boolean(user.disabled),
    };
  }

  /**
   * Permanently deletes a Firebase Auth user account by UID.
   * Treats USER_NOT_FOUND as an idempotent success so retries never get stuck.
   */
  async deleteAuthUser(uid) {
    const safeUid = assertSafeUid(uid);
    const accessToken = await this._getAuthAccessToken();
    const res = await this.fetchFn(`${this.baseUrl}/accounts:delete`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ localId: safeUid }),
    });

    if (res.status === 404) {
      return { deleted: false, alreadyDeleted: true };
    }
    if (!res.ok) {
      const errorCode = await parseIdentityToolkitError(res);
      if (errorCode.toUpperCase().includes("USER_NOT_FOUND")) {
        return { deleted: false, alreadyDeleted: true };
      }
      const err = new Error(`Firebase Auth deletion failed (${errorCode})`);
      err.status = res.status >= 500 || res.status === 429 ? 503 : 502;
      err.errorCode = errorCode;
      throw err;
    }

    return { deleted: true, alreadyDeleted: false };
  }
}
