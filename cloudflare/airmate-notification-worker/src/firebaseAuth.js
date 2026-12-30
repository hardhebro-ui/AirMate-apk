/**
 * Cryptographic Firebase ID token verification using WebCrypto & Google's published JWK set.
 * Compatible with Cloudflare Workers runtime (zero Node.js dependencies).
 */

const GOOGLE_JWK_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

const SAFE_UID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
const MAX_CLOCK_SKEW_SECONDS = 30;
const MIN_REFRESH_INTERVAL_MS = 60_000;
const DEFAULT_CACHE_TTL_MS = 3_600_000;

let cachedKeys = null;
let cachedKeysExpiresAt = 0;
let lastKeyFetchAt = 0;

function base64UrlDecode(str) {
  if (typeof str !== "string" || str.length === 0) {
    throw new Error("Invalid base64url segment");
  }
  const padded = str.replace(/-/g, "+").replace(/_/g, "/");
  const padLen = (4 - (padded.length % 4)) % 4;
  const binary = atob(padded + "=".repeat(padLen));
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function decodeJsonSegment(segment) {
  const bytes = base64UrlDecode(segment);
  const text = new TextDecoder().decode(bytes);
  return JSON.parse(text);
}

function parseMaxAgeMs(cacheControl) {
  if (typeof cacheControl !== "string") return DEFAULT_CACHE_TTL_MS;
  const match = cacheControl.match(/max-age=(\d+)/i);
  if (!match) return DEFAULT_CACHE_TTL_MS;
  const seconds = Number(match[1]);
  if (!Number.isFinite(seconds) || seconds <= 0) return DEFAULT_CACHE_TTL_MS;
  return Math.min(seconds * 1000, 24 * 3_600_000);
}

export function resetFirebaseKeyCacheForTests() {
  cachedKeys = null;
  cachedKeysExpiresAt = 0;
  lastKeyFetchAt = 0;
}

async function fetchGoogleJwks(fetchFn, forceRefresh = false) {
  const now = Date.now();
  if (!forceRefresh && cachedKeys && now < cachedKeysExpiresAt) {
    return cachedKeys;
  }
  if (forceRefresh && cachedKeys && now - lastKeyFetchAt < MIN_REFRESH_INTERVAL_MS) {
    return cachedKeys;
  }

  lastKeyFetchAt = now;
  const res = await fetchFn(GOOGLE_JWK_URL, { method: "GET" });
  if (!res.ok) {
    throw new Error(`Failed to fetch Firebase signing keys (HTTP ${res.status})`);
  }
  const body = await res.json();
  if (!body || !Array.isArray(body.keys)) {
    throw new Error("Invalid Firebase JWK response");
  }
  const map = new Map();
  for (const jwk of body.keys) {
    if (jwk && typeof jwk.kid === "string" && jwk.kty === "RSA") {
      map.set(jwk.kid, jwk);
    }
  }
  if (map.size === 0) {
    throw new Error("No valid RSA signing keys found");
  }
  cachedKeys = map;
  cachedKeysExpiresAt = now + parseMaxAgeMs(res.headers && res.headers.get("cache-control"));
  return map;
}

export class AuthError extends Error {
  constructor(message, status = 401) {
    super(message);
    this.name = "AuthError";
    this.status = status;
  }
}

export async function verifyFirebaseIdToken({
  authorizationHeader,
  projectId,
  fetchFn = fetch,
  nowSec = Math.floor(Date.now() / 1000),
}) {
  if (!projectId) {
    throw new Error("FIREBASE_PROJECT_ID is not configured");
  }
  if (typeof authorizationHeader !== "string" || !authorizationHeader.startsWith("Bearer ")) {
    throw new AuthError("Missing or malformed Authorization header");
  }
  const token = authorizationHeader.slice("Bearer ".length).trim();
  if (!token || token.length > 8192) {
    throw new AuthError("Invalid Bearer token");
  }

  const parts = token.split(".");
  if (parts.length !== 3) {
    throw new AuthError("Malformed JWT");
  }

  let header;
  let payload;
  let signature;
  try {
    header = decodeJsonSegment(parts[0]);
    payload = decodeJsonSegment(parts[1]);
    signature = base64UrlDecode(parts[2]);
  } catch {
    throw new AuthError("JWT could not be decoded");
  }

  if (!header || header.alg !== "RS256" || typeof header.kid !== "string" || !header.kid) {
    throw new AuthError("Unsupported JWT header");
  }

  const expectedIssuer = `https://securetoken.google.com/${projectId}`;
  if (!payload || typeof payload !== "object") {
    throw new AuthError("Invalid JWT payload");
  }
  if (payload.iss !== expectedIssuer) {
    throw new AuthError("Invalid token issuer");
  }
  if (payload.aud !== projectId) {
    throw new AuthError("Invalid token audience");
  }
  if (typeof payload.exp !== "number" || !Number.isFinite(payload.exp) || payload.exp <= nowSec) {
    throw new AuthError("Token has expired");
  }
  if (
    typeof payload.iat !== "number" ||
    !Number.isFinite(payload.iat) ||
    payload.iat > nowSec + MAX_CLOCK_SKEW_SECONDS
  ) {
    throw new AuthError("Invalid token issued-at time");
  }
  if (
    payload.auth_time !== undefined &&
    (typeof payload.auth_time !== "number" || payload.auth_time > nowSec + MAX_CLOCK_SKEW_SECONDS)
  ) {
    throw new AuthError("Invalid token auth_time");
  }
  if (typeof payload.sub !== "string" || !SAFE_UID_REGEX.test(payload.sub)) {
    throw new AuthError("Invalid token subject UID");
  }

  let jwkMap = await fetchGoogleJwks(fetchFn, false);
  let jwk = jwkMap.get(header.kid);
  if (!jwk) {
    jwkMap = await fetchGoogleJwks(fetchFn, true);
    jwk = jwkMap.get(header.kid);
  }
  if (!jwk) {
    throw new AuthError("Unknown token signing key");
  }

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"]
  );

  const signingInput = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signature,
    signingInput
  );
  if (!valid) {
    throw new AuthError("Invalid token signature");
  }

  const rawEmail = typeof payload.email === "string" ? payload.email.trim().toLowerCase() : "";
  const normalizedEmail = rawEmail && rawEmail.includes("@") && rawEmail.length <= 254 ? rawEmail : null;
  const rawAuthTime =
    typeof payload.auth_time === "number" && Number.isFinite(payload.auth_time) && payload.auth_time > 0
      ? payload.auth_time
      : null;

  return {
    uid: payload.sub,
    authTime: payload.auth_time || payload.iat,
    rawAuthTime,
    emailVerified: Boolean(payload.email_verified),
    email: normalizedEmail,
  };
}
