/**
 * AirMate Spark-compatible push notification backend on Cloudflare Workers Free.
 *
 * Routes:
 *   GET  /health                     -> Lightweight health check (no secrets or Firestore reads)
 *   POST /v1/notifications/dispatch  -> Authenticated event dispatch with full Firestore verification
 *   POST /v1/notifications/test      -> Authenticated self-only live push check (rate-limited)
 *   POST /v1/account/cleanup         -> Authenticated owner-only cross-collection deletion cleanup
 */

import { AuthError, verifyFirebaseIdToken } from "./firebaseAuth.js";
import { getGoogleAccessToken } from "./googleOAuth.js";
import { FirestoreRestClient } from "./firestoreRest.js";
import { handleDispatchEvent, ValidationError } from "./eventHandlers.js";
import { AccountCleanupError, handleAccountCleanup } from "./accountCleanup.js";
import {
  parseBooleanFlag,
  runCancelledEventCleanup,
} from "./cancelledEventCleanup.js";
import {
  deliverVerifiedNotification,
  deterministicDedupeKey,
} from "./notificationCore.js";

const MAX_REQUEST_BODY_BYTES = 4096;
const FORBIDDEN_TEST_KEYS = new Set([
  "recipientUid",
  "recipientId",
  "token",
  "fcmToken",
  "tokens",
  "title",
  "body",
  "message",
  "collection",
  "path",
]);

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

export function createWorkerHandler(deps = {}) {
  const verifyIdTokenFn = deps.verifyFirebaseIdToken || verifyFirebaseIdToken;
  const getAccessTokenFn = deps.getGoogleAccessToken || getGoogleAccessToken;
  const createFirestoreFn =
    deps.createFirestore || ((cfg) => new FirestoreRestClient(cfg));
  const fetchFn = deps.fetchFn || ((url, init) => fetch(url, init));
  const nowProvider = deps.nowProvider || (() => new Date());

  return {
    async fetch(request, env) {
      const url = new URL(request.url);
      const projectId = (env && env.FIREBASE_PROJECT_ID) || "project-life-1066c";
      const databaseId = (env && env.FIRESTORE_DATABASE_ID) || "(default)";

      if (url.pathname === "/health") {
        if (request.method !== "GET") {
          return jsonResponse({ ok: false, error: "Method not allowed" }, 405);
        }
        return jsonResponse({
          ok: true,
          service: "airmate-notification-worker",
          project: projectId,
        });
      }

      const isDispatchRoute = url.pathname === "/v1/notifications/dispatch";
      const isTestRoute = url.pathname === "/v1/notifications/test";
      const isAccountCleanupRoute = url.pathname === "/v1/account/cleanup";
      if (!isDispatchRoute && !isTestRoute && !isAccountCleanupRoute) {
        return jsonResponse({ ok: false, error: "Not found" }, 404);
      }

      if (request.method !== "POST") {
        return jsonResponse({ ok: false, error: "Method not allowed" }, 405);
      }

      const contentType = request.headers.get("content-type") || "";
      if (!contentType.toLowerCase().includes("application/json")) {
        return jsonResponse({ ok: false, error: "Content-Type must be application/json" }, 415);
      }

      let rawBody;
      try {
        rawBody = await request.text();
      } catch {
        return jsonResponse({ ok: false, error: "Failed to read request body" }, 400);
      }
      if (new TextEncoder().encode(rawBody).byteLength > MAX_REQUEST_BODY_BYTES) {
        return jsonResponse({ ok: false, error: "Request body too large" }, 413);
      }

      let parsedBody;
      try {
        parsedBody = JSON.parse(rawBody);
      } catch {
        return jsonResponse({ ok: false, error: "Invalid JSON body" }, 400);
      }

      if (isTestRoute) {
        if (!parsedBody || typeof parsedBody !== "object" || Array.isArray(parsedBody)) {
          return jsonResponse({ ok: false, error: "Request body must be a JSON object" }, 400);
        }
        for (const key of Object.keys(parsedBody)) {
          if (FORBIDDEN_TEST_KEYS.has(key)) {
            return jsonResponse({ ok: false, error: `Disallowed request field: ${key}` }, 400);
          }
        }
      }

      if (isAccountCleanupRoute) {
        if (!parsedBody || typeof parsedBody !== "object" || Array.isArray(parsedBody)) {
          return jsonResponse({ ok: false, error: "Request body must be a JSON object" }, 400);
        }
        // Reject ALL client-supplied fields (never accept uid/userId/path/collection from client).
        const suppliedKeys = Object.keys(parsedBody);
        if (suppliedKeys.length > 0) {
          return jsonResponse({ ok: false, error: "Request body must be empty" }, 400);
        }
      }

      let authClaims;
      try {
        authClaims = await verifyIdTokenFn({
          authorizationHeader: request.headers.get("authorization"),
          projectId,
          fetchFn,
          nowSec: Math.floor(nowProvider().getTime() / 1000),
        });
      } catch (err) {
        const reason = err && typeof err.message === "string" ? err.message.slice(0, 64) : "auth_error";
        if (err instanceof AuthError || (err && err.status === 401)) {
          console.warn(
            JSON.stringify({
              event: "auth_rejected",
              projectId,
              reason,
            })
          );
          return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
        }
        console.error(
          JSON.stringify({
            event: "auth_unavailable",
            projectId,
            reason,
          })
        );
        return jsonResponse({ ok: false, error: "Authentication service unavailable" }, 503);
      }

      let accessToken;
      try {
        accessToken = await getAccessTokenFn({
          serviceAccountJson: env && env.AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON,
          fetchFn,
          nowMs: nowProvider().getTime(),
        });
      } catch (err) {
        const errorCode =
          (err && typeof err.errorCode === "string" && err.errorCode) ||
          (err && typeof err.message === "string" ? err.message.slice(0, 64) : "OAUTH_ERROR");
        console.error(JSON.stringify({ event: "oauth_error", projectId, errorCode }));
        return jsonResponse({ ok: false, error: "Notification backend not configured" }, 503);
      }

      const firestore = createFirestoreFn({
        projectId,
        databaseId,
        accessToken,
        fetchFn,
      });

      if (isAccountCleanupRoute) {
        try {
          const result = await handleAccountCleanup({
            authUid: authClaims.uid,
            authTime: authClaims.authTime,
            nowSec: Math.floor(nowProvider().getTime() / 1000),
            firestore,
          });
          console.log(
            JSON.stringify({
              event: "account_cleanup_pass",
              projectId,
              hasMore: result.hasMore,
              deleted: result.deleted,
            })
          );
          return jsonResponse(result, 200);
        } catch (err) {
          const status =
            err instanceof AccountCleanupError || (err && Number.isInteger(err.status))
              ? err.status
              : 500;
          const errorCode =
            (err && typeof err.errorCode === "string" && err.errorCode) || "CLEANUP_ERROR";
          const safeMessage =
            status >= 400 && status < 500
              ? err.message
              : "Temporary account cleanup failure";
          console.error(
            JSON.stringify({
              event: "account_cleanup_error",
              projectId,
              status,
              errorCode,
            })
          );
          return jsonResponse(
            {
              ok: false,
              error: safeMessage,
              errorCode,
              retryable: status === 429 || status >= 500,
            },
            status
          );
        }
      }

      if (isTestRoute) {
        try {
          const nowMs = nowProvider().getTime();
          const minuteBucket = Math.floor(nowMs / 60_000);
          const dedupeKey = await deterministicDedupeKey([
            "PUSH_TEST",
            authClaims.uid,
            String(minuteBucket),
          ]);
          const outcome = await deliverVerifiedNotification({
            firestore,
            projectId,
            accessToken,
            event: {
              recipientId: authClaims.uid,
              actorId: null,
              actorName: "AirMate",
              type: "SYSTEM",
              category: "PUSH_TEST",
              title: "AirMate test notification",
              body: "Live push notifications are active on this device.",
              targetType: "SETTINGS",
              targetId: "notification_settings",
              dedupeKey,
              allowSelf: true,
              skipBlockCheck: true,
            },
            fetchFn,
            nowProvider,
            skipBlockCheck: true,
          });
          const statusCode = outcome.retryable ? 503 : 200;
          return jsonResponse(
            {
              ok: !outcome.retryable,
              retryable: Boolean(outcome.retryable),
              count: 1,
              outcomes: [
                {
                  status: outcome.status,
                  dedupeKey: outcome.dedupeKey,
                  ...(typeof outcome.tokenCount === "number" ? { tokenCount: outcome.tokenCount } : {}),
                  ...(outcome.notificationWritten === true ? { notificationWritten: true } : {}),
                  ...(outcome.prunedTokenCount ? { prunedTokenCount: outcome.prunedTokenCount } : {}),
                  ...(Array.isArray(outcome.errorCodes) && outcome.errorCodes.length > 0
                    ? { errorCodes: outcome.errorCodes }
                    : {}),
                },
              ],
            },
            statusCode
          );
        } catch (err) {
          const status = err && Number.isInteger(err.status) ? err.status : 500;
          const errorCode =
            (err && typeof err.errorCode === "string" && err.errorCode) || "INTERNAL_ERROR";
          const errorName = (err && typeof err.name === "string" && err.name.slice(0, 48)) || "Error";
          console.error(JSON.stringify({ event: "push_test_error", status, errorCode, errorName }));
          return jsonResponse(
            {
              ok: false,
              error: "Temporary notification delivery failure",
              errorCode,
              retryable: status === 429 || status >= 500,
            },
            status
          );
        }
      }

      try {
        const result = await handleDispatchEvent({
          authUid: authClaims.uid,
          body: parsedBody,
          firestore,
          projectId,
          accessToken,
          fetchFn,
          nowProvider,
        });

        const statusCode = result.retryable ? 503 : 200;
        const outcomeStatuses = result.outcomes.map((o) => o.status);
        const hasDeliveryProblem = outcomeStatuses.some(
          (s) => s === "FAILED" || s === "PARTIAL_FAILURE" || s === "NO_TOKENS" || s === "RETRYABLE_ERROR"
        );
        const logPayload = {
          event: hasDeliveryProblem ? "dispatch_delivery_attention" : "dispatch_complete",
          eventType: String(parsedBody.eventType || "").toUpperCase(),
          count: result.count,
          retryable: result.retryable,
          outcomes: result.outcomes.map((o) => ({
            status: o.status,
            ...(typeof o.tokenCount === "number" ? { tokenCount: o.tokenCount } : {}),
            ...(Array.isArray(o.errorCodes) && o.errorCodes.length > 0
              ? { errorCodes: o.errorCodes }
              : {}),
          })),
        };
        if (hasDeliveryProblem) {
          console.error(JSON.stringify(logPayload));
        } else {
          console.log(JSON.stringify(logPayload));
        }
        return jsonResponse(
          {
            ok: !result.retryable,
            retryable: result.retryable,
            count: result.count,
            outcomes: result.outcomes,
          },
          statusCode
        );
      } catch (err) {
        const status = err instanceof ValidationError || (err && Number.isInteger(err.status))
          ? err.status
          : 500;
        const errorCode =
          (err && typeof err.errorCode === "string" && err.errorCode) ||
          (status >= 400 && status < 500 ? "VALIDATION_ERROR" : "INTERNAL_ERROR");
        const safeMessage =
          status >= 400 && status < 500
            ? err.message
            : "Temporary notification delivery failure";
        const errorName = (err && typeof err.name === "string" && err.name.slice(0, 48)) || "Error";
        console.error(
          JSON.stringify({
            event: "dispatch_error",
            eventType: String(parsedBody.eventType || "").toUpperCase(),
            status,
            errorCode,
            errorName,
          })
        );
        return jsonResponse(
          {
            ok: false,
            error: safeMessage,
            errorCode,
            retryable: status === 429 || status >= 500,
          },
          status
        );
      }
    },

    async scheduled(_controller, env, ctx) {
      const projectId = (env && env.FIREBASE_PROJECT_ID) || "project-life-1066c";
      const databaseId = (env && env.FIRESTORE_DATABASE_ID) || "(default)";
      const enabled = parseBooleanFlag(env && env.CANCELLED_EVENT_CLEANUP_ENABLED, false);

      if (!enabled) {
        console.log(
          JSON.stringify({
            event: "cancelled_event_cleanup_disabled",
            projectId,
          })
        );
        return;
      }

      const task = (async () => {
        const nowMs = nowProvider().getTime();
        let accessToken;
        try {
          accessToken = await getAccessTokenFn({
            serviceAccountJson: env && env.AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON,
            fetchFn,
            nowMs,
          });
        } catch (err) {
          const errorCode =
            (err && typeof err.errorCode === "string" && err.errorCode) || "OAUTH_ERROR";
          console.error(
            JSON.stringify({
              event: "cancelled_event_cleanup_oauth_error",
              projectId,
              errorCode,
            })
          );
          return;
        }

        const firestore = createFirestoreFn({
          projectId,
          databaseId,
          accessToken,
          fetchFn,
        });

        try {
          const report = await runCancelledEventCleanup({
            firestore,
            env: env || {},
            nowMs,
            initialSubrequestsUsed: 1, // Account conservatively for OAuth token exchange
          });
          console.log(
            JSON.stringify({
              event: "cancelled_event_cleanup_run",
              projectId,
              status: report.status,
              dryRun: report.dryRun,
              retentionDays: report.retentionDays,
              hasMore: report.hasMore,
              subrequestsUsed: report.subrequestsUsed,
              eventsEvaluated: report.eventsEvaluated,
              eventsEligible: report.eventsEligible,
              eventsDeleted: report.eventsDeleted,
              skipped: report.skipped,
              deletedChildren: report.deletedChildren,
              anomalyCount: report.anomalies.length,
              errorCount: report.errors.length,
            })
          );
        } catch (err) {
          const errorCode =
            (err && typeof err.name === "string" && err.name) || "CLEANUP_FAILED";
          console.error(
            JSON.stringify({
              event: "cancelled_event_cleanup_failed",
              projectId,
              errorCode,
            })
          );
        }
      })();

      if (ctx && typeof ctx.waitUntil === "function") {
        ctx.waitUntil(task);
      } else {
        await task;
      }
    },
  };
}

export default createWorkerHandler();
