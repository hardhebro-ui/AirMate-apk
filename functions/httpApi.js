"use strict";

const { resolveConfig } = require("./config");
const {
  DispatchError,
  handleDispatchRequest,
  handleSelfTestPush,
} = require("./eventHandlers");
const {
  AccountDeletionError,
  requestAccountDeletion,
  getAccountDeletionStatus,
  cancelAccountDeletion,
} = require("./accountDeletion");

const MAX_BODY_BYTES = 4096;

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.status(status);
  if (typeof res.set === "function") {
    res.set("Content-Type", "application/json; charset=utf-8");
    res.set("Cache-Control", "no-store");
    res.set("X-Content-Type-Options", "nosniff");
  } else if (typeof res.setHeader === "function") {
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Content-Type-Options", "nosniff");
  }
  if (typeof res.send === "function") {
    res.send(body);
  } else {
    res.end(body);
  }
}

function extractHeader(req, name) {
  const headers = req && req.headers ? req.headers : {};
  const lower = name.toLowerCase();
  for (const [k, v] of Object.entries(headers)) {
    if (k.toLowerCase() === lower) {
      return Array.isArray(v) ? v[0] : v;
    }
  }
  return undefined;
}

function extractPathname(req) {
  const raw = String((req && (req.path || req.url)) || "/");
  const qIdx = raw.indexOf("?");
  const withoutQuery = qIdx >= 0 ? raw.slice(0, qIdx) : raw;
  const trimmed = withoutQuery.replace(/\/+$/, "");
  return trimmed || "/";
}

function extractBearerToken(req) {
  const authHeader = String(extractHeader(req, "authorization") || "").trim();
  const match = /^Bearer\s+([A-Za-z0-9._-]{20,4096})$/.exec(authHeader);
  return match ? match[1] : null;
}

function parseJsonBodyStrict(req) {
  const contentType = String(extractHeader(req, "content-type") || "").toLowerCase();
  if (!contentType.startsWith("application/json")) {
    throw new DispatchError("Content-Type must be application/json", 415, "UNSUPPORTED_MEDIA_TYPE");
  }
  const rawBuf = req && req.rawBody ? req.rawBody : null;
  if (rawBuf && Buffer.byteLength(rawBuf) > MAX_BODY_BYTES) {
    throw new DispatchError("Request body exceeds maximum allowed size", 413, "PAYLOAD_TOO_LARGE");
  }
  if (rawBuf !== null) {
    const text = rawBuf.toString("utf8").trim();
    if (!text) return {};
    try {
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new DispatchError("Request body must be a JSON object", 400, "INVALID_JSON");
      }
      return parsed;
    } catch (err) {
      if (err instanceof DispatchError) throw err;
      throw new DispatchError("Malformed JSON body", 400, "INVALID_JSON");
    }
  }
  if (req.body === undefined || req.body === null) return {};
  if (typeof req.body === "string") {
    if (Buffer.byteLength(req.body, "utf8") > MAX_BODY_BYTES) {
      throw new DispatchError("Request body exceeds maximum allowed size", 413, "PAYLOAD_TOO_LARGE");
    }
    const text = req.body.trim();
    if (!text) return {};
    try {
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new DispatchError("Request body must be a JSON object", 400, "INVALID_JSON");
      }
      return parsed;
    } catch (err) {
      if (err instanceof DispatchError) throw err;
      throw new DispatchError("Malformed JSON body", 400, "INVALID_JSON");
    }
  }
  if (typeof req.body === "object" && !Array.isArray(req.body)) {
    if (Buffer.byteLength(JSON.stringify(req.body), "utf8") > MAX_BODY_BYTES) {
      throw new DispatchError("Request body exceeds maximum allowed size", 413, "PAYLOAD_TOO_LARGE");
    }
    return req.body;
  }
  throw new DispatchError("Request body must be a JSON object", 400, "INVALID_JSON");
}

function assertEmptyJsonObject(body) {
  if (!body || typeof body !== "object" || Array.isArray(body) || Object.keys(body).length > 0) {
    throw new AccountDeletionError(
      "This endpoint requires an empty JSON object body.",
      400,
      "UNEXPECTED_REQUEST_FIELDS",
      false
    );
  }
}

async function verifyCaller(req, auth) {
  const token = extractBearerToken(req);
  if (!token) {
    throw new AccountDeletionError("Missing or invalid Authorization header.", 401, "UNAUTHORIZED", false);
  }
  if (!auth || typeof auth.verifyIdToken !== "function") {
    throw new AccountDeletionError("Auth verification unavailable.", 503, "AUTH_NOT_CONFIGURED", true);
  }
  let decoded;
  try {
    decoded = await auth.verifyIdToken(token, true);
  } catch (err) {
    const code = String((err && err.code) || "");
    const revoked = code.includes("revoked");
    throw new AccountDeletionError(
      revoked ? "Your session was revoked. Please sign in again." : "Invalid or expired ID token.",
      401,
      revoked ? "TOKEN_REVOKED" : "UNAUTHORIZED",
      false
    );
  }
  const uid = decoded && typeof decoded.uid === "string" ? decoded.uid : null;
  if (!uid) {
    throw new AccountDeletionError("Invalid token subject.", 401, "UNAUTHORIZED", false);
  }
  // Strictly preserve numeric auth_time only (never substitute iat).
  const authTime =
    decoded && typeof decoded.auth_time === "number" && Number.isFinite(decoded.auth_time)
      ? decoded.auth_time
      : null;
  return { uid, authTime };
}

/**
 * Pure HTTP handler factory matching every AirMate backend route cleanly.
 * Designed for Firebase Cloud Functions Gen 2 (`onRequest`) AND fast unit testing.
 */
function createApiHandler({
  db,
  auth,
  messaging,
  getEnv = () => process.env,
  nowProvider = () => new Date(),
  nowMsProvider = () => Date.now(),
  taskScheduler = null,
  emailNotifier = undefined,
  log = (entry) => console.log(JSON.stringify(entry)),
}) {
  return async function handleRequest(req, res) {
    const method = String((req && req.method) || "GET").toUpperCase();
    const path = extractPathname(req);
    const env = getEnv() || {};
    const config = resolveConfig(env);

    try {
      if (path === "/health") {
        if (method !== "GET") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        return sendJson(res, 200, {
          ok: true,
          service: "airmate-google-backend",
          runtime: "firebase-functions-gen2",
          projectId: config.projectId,
          region: config.region,
          emailStatus: "EMAIL_DISABLED",
          graceDeletionEnabled: config.accountDeletionGraceEnabled,
          deletionProcessingEnabled: config.accountDeletionProcessingEnabled,
          deletionDryRun: config.accountDeletionDryRun,
          cancelledEventCleanupEnabled: config.cancelledEventCleanupEnabled,
          cleanupDryRun: config.cleanupDryRun,
        });
      }

      if (path === "/v1/account/cleanup") {
        return sendJson(res, 410, {
          ok: false,
          errorCode: "GRACE_PERIOD_REQUIRED",
          message: "Immediate account deletion has been retired. Use the 7-day grace deletion endpoint.",
          retryable: false,
        });
      }

      if (path === "/v1/notifications/dispatch") {
        if (method !== "POST") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        const caller = await verifyCaller(req, auth);
        const body = parseJsonBodyStrict(req);
        const out = await handleDispatchRequest({
          body,
          authUid: caller.uid,
          db,
          messaging,
          nowProvider,
          nowMsProvider,
          maxEventFanout: config.maxEventFanoutPerRequest,
        });
        log({ event: "notifications_dispatch", eventType: out.eventType, dispatched: out.dispatched });
        return sendJson(res, 200, out);
      }

      if (path === "/v1/notifications/test") {
        if (method !== "POST") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        const caller = await verifyCaller(req, auth);
        const body = parseJsonBodyStrict(req);
        const out = await handleSelfTestPush({
          body,
          authUid: caller.uid,
          db,
          messaging,
          nowProvider,
          nowMsProvider,
        });
        log({ event: "notifications_test", status: out.status });
        return sendJson(res, 200, out);
      }

      if (path === "/v1/account/deletion/request") {
        if (method !== "POST") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        const caller = await verifyCaller(req, auth);
        const body = parseJsonBodyStrict(req);
        assertEmptyJsonObject(body);
        const out = await requestAccountDeletion({
          authUid: caller.uid,
          authTime: caller.authTime,
          nowMs: nowMsProvider(),
          db,
          auth,
          env,
          taskScheduler,
          ...(emailNotifier ? { emailNotifier } : {}),
        });
        log({
          event: "account_deletion_requested",
          alreadyPending: out.alreadyPending,
          taskScheduled: out.taskScheduled,
          emailStatus: out.emailStatus,
        });
        return sendJson(res, 200, out);
      }

      if (path === "/v1/account/deletion/status") {
        if (method !== "GET") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        const caller = await verifyCaller(req, auth);
        const out = await getAccountDeletionStatus({
          authUid: caller.uid,
          nowMs: nowMsProvider(),
          db,
        });
        return sendJson(res, 200, out);
      }

      if (path === "/v1/account/deletion/cancel") {
        if (method !== "POST") {
          return sendJson(res, 405, { ok: false, errorCode: "METHOD_NOT_ALLOWED" });
        }
        const caller = await verifyCaller(req, auth);
        const body = parseJsonBodyStrict(req);
        assertEmptyJsonObject(body);
        const out = await cancelAccountDeletion({
          authUid: caller.uid,
          nowMs: nowMsProvider(),
          db,
          ...(emailNotifier ? { emailNotifier } : {}),
        });
        log({
          event: "account_deletion_restored",
          alreadyRestored: out.alreadyRestored,
          emailStatus: out.emailStatus,
        });
        return sendJson(res, 200, out);
      }

      return sendJson(res, 404, { ok: false, errorCode: "NOT_FOUND" });
    } catch (err) {
      if (err instanceof DispatchError || err instanceof AccountDeletionError) {
        return sendJson(res, err.status || 400, {
          ok: false,
          errorCode: err.errorCode || "REQUEST_ERROR",
          message: err.message,
          retryable: Boolean(err.retryable),
        });
      }
      log({
        event: "http_internal_error",
        path,
        errorCode: String((err && (err.code || err.name)) || "INTERNAL_ERROR").slice(0, 64),
      });
      return sendJson(res, 500, {
        ok: false,
        errorCode: "INTERNAL_ERROR",
        message: "An unexpected server error occurred.",
        retryable: true,
      });
    }
  };
}

module.exports = {
  MAX_BODY_BYTES,
  createApiHandler,
};
