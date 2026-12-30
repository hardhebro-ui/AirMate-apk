/**
 * Google Cloud Service Account OAuth 2.0 access token exchange using WebCrypto RS256 JWT signing.
 * Compatible with Cloudflare Workers Free (no Node.js APIs, no Firebase Admin SDK).
 */

const ALLOWED_TOKEN_URI = "https://oauth2.googleapis.com/token";
const REQUIRED_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/firebase.messaging",
];
const REFRESH_BUFFER_MS = 120_000;

const MAX_OAUTH_CACHE_ENTRIES = 16;

const tokenCache = new Map();

function normalizeScopeString(scopes) {
  const rawList = Array.isArray(scopes)
    ? scopes
    : String(scopes || "")
        .split(/\s+/);
  const unique = Array.from(
    new Set(rawList.map((s) => String(s || "").trim()).filter(Boolean))
  ).sort();
  return unique.join(" ");
}

function buildCacheKey(clientEmail, scopes) {
  return `${clientEmail}|${normalizeScopeString(scopes)}`;
}

function pruneTokenCache(nowMs) {
  for (const [key, entry] of tokenCache.entries()) {
    if (!entry || nowMs >= entry.expiresAt) {
      tokenCache.delete(key);
    }
  }
  while (tokenCache.size > MAX_OAUTH_CACHE_ENTRIES) {
    const oldestKey = tokenCache.keys().next().value;
    if (oldestKey === undefined) break;
    tokenCache.delete(oldestKey);
  }
}

export function hasValidCachedOAuthToken({
  serviceAccountJson,
  scopes = REQUIRED_SCOPES,
  nowMs = Date.now(),
}) {
  try {
    const sa = parseServiceAccount(serviceAccountJson);
    const cacheKey = buildCacheKey(sa.clientEmail, scopes);
    const entry = tokenCache.get(cacheKey);
    return Boolean(entry && nowMs < entry.expiresAt);
  } catch {
    return false;
  }
}

function base64UrlEncodeBytes(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function base64UrlEncodeJson(obj) {
  return base64UrlEncodeBytes(new TextEncoder().encode(JSON.stringify(obj)));
}

function pemToArrayBuffer(pem) {
  const cleaned = String(pem || "")
    .replace(/\\n/g, "\n")
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  if (!cleaned) {
    throw new Error("Service account private_key is empty");
  }
  const binary = atob(cleaned);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes.buffer;
}

export function resetOAuthCacheForTests() {
  tokenCache.clear();
}

export function parseServiceAccount(rawJson) {
  if (!rawJson || typeof rawJson !== "string") {
    throw new Error("AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON secret is missing");
  }
  let parsed;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    throw new Error("AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON");
  }
  if (!parsed.client_email || typeof parsed.client_email !== "string") {
    throw new Error("Service account missing client_email");
  }
  if (!parsed.private_key || typeof parsed.private_key !== "string") {
    throw new Error("Service account missing private_key");
  }
  const tokenUri = parsed.token_uri || ALLOWED_TOKEN_URI;
  if (tokenUri !== ALLOWED_TOKEN_URI) {
    throw new Error("Service account token_uri is not allowed");
  }
  return {
    clientEmail: parsed.client_email,
    privateKey: parsed.private_key,
    projectId: parsed.project_id || null,
    tokenUri: ALLOWED_TOKEN_URI,
  };
}

export async function getGoogleAccessToken({
  serviceAccountJson,
  scopes = REQUIRED_SCOPES,
  fetchFn = fetch,
  nowMs = Date.now(),
}) {
  const sa = parseServiceAccount(serviceAccountJson);
  const scopeString = normalizeScopeString(scopes);
  const cacheKey = `${sa.clientEmail}|${scopeString}`;

  pruneTokenCache(nowMs);
  const cached = tokenCache.get(cacheKey);
  if (cached && nowMs < cached.expiresAt) {
    // Refresh insertion order for simple LRU eviction.
    tokenCache.delete(cacheKey);
    tokenCache.set(cacheKey, cached);
    return cached.token;
  }

  const nowSec = Math.floor(nowMs / 1000);
  const headerB64 = base64UrlEncodeJson({ alg: "RS256", typ: "JWT" });
  const claimB64 = base64UrlEncodeJson({
    iss: sa.clientEmail,
    scope: scopeString,
    aud: ALLOWED_TOKEN_URI,
    iat: nowSec,
    exp: nowSec + 3600,
  });
  const signingInput = `${headerB64}.${claimB64}`;

  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToArrayBuffer(sa.privateKey),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const sigBuf = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    key,
    new TextEncoder().encode(signingInput)
  );
  const assertion = `${signingInput}.${base64UrlEncodeBytes(new Uint8Array(sigBuf))}`;

  const body = new URLSearchParams({
    grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
    assertion,
  });

  const res = await fetchFn(ALLOWED_TOKEN_URI, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: body.toString(),
  });

  if (!res.ok) {
    let oauthCode = `HTTP_${res.status}`;
    try {
      const errJson = await res.json();
      if (errJson && typeof errJson.error === "string") {
        oauthCode = errJson.error.replace(/[^a-zA-Z0-9_]/g, "_").slice(0, 48);
      }
    } catch {
      // Non-JSON OAuth error response
    }
    const err = new Error(`Google OAuth token exchange failed (${oauthCode})`);
    err.errorCode = oauthCode;
    throw err;
  }
  const data = await res.json();
  if (!data || typeof data.access_token !== "string" || !data.access_token) {
    throw new Error("Google OAuth response missing access_token");
  }
  const expiresInSec = Number(data.expires_in) > 0 ? Number(data.expires_in) : 3600;
  const expiresAt = nowMs + Math.max(60_000, expiresInSec * 1000 - REFRESH_BUFFER_MS);
  tokenCache.set(cacheKey, { token: data.access_token, expiresAt });
  pruneTokenCache(nowMs);
  return data.access_token;
}

export { REQUIRED_SCOPES, ALLOWED_TOKEN_URI, MAX_OAUTH_CACHE_ENTRIES };
