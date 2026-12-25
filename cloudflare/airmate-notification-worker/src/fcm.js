/**
 * Firebase Cloud Messaging HTTP v1 sender using Web Fetch API.
 * Never logs or returns raw FCM registration tokens.
 */

const MAX_CONCURRENT_SENDS = 5;

export function classifyFcmError(httpStatus, errorBody) {
  const errObj = errorBody && errorBody.error ? errorBody.error : {};
  const details = Array.isArray(errObj.details) ? errObj.details : [];
  const fcmCode =
    details
      .map((d) => (d && typeof d.errorCode === "string" ? d.errorCode : ""))
      .find(Boolean) ||
    (typeof errObj.status === "string" ? errObj.status : "") ||
    "";
  const msg = typeof errObj.message === "string" ? errObj.message.toLowerCase() : "";

  const isInvalidToken =
    fcmCode === "UNREGISTERED" ||
    fcmCode === "SENDER_ID_MISMATCH" ||
    (fcmCode === "INVALID_ARGUMENT" &&
      (msg.includes("registration token") || msg.includes("not a valid fcm")));

  const isRetryable =
    httpStatus === 429 ||
    httpStatus === 500 ||
    httpStatus === 502 ||
    httpStatus === 503 ||
    httpStatus === 504 ||
    fcmCode === "UNAVAILABLE" ||
    fcmCode === "INTERNAL" ||
    fcmCode === "QUOTA_EXCEEDED";

  return {
    errorCode: fcmCode || `HTTP_${httpStatus}`,
    isInvalidToken,
    isRetryable,
  };
}

export function buildFcmHttpV1Message({ token, record, channelId, dedupeKey }) {
  return {
    message: {
      token,
      notification: {
        title: record.title,
        body: record.body,
      },
      data: {
        notificationId: String(dedupeKey || ""),
        type: String(record.type || "SYSTEM"),
        category: String(record.category || ""),
        targetType: String(record.targetType || ""),
        targetId: String(record.targetId || ""),
        secondaryId: String(record.secondaryId || ""),
        actorName: String(record.actorName || ""),
        title: String(record.title || ""),
        body: String(record.body || ""),
      },
      android: {
        priority: "HIGH",
        collapse_key: String(dedupeKey || "").slice(0, 64),
        notification: {
          channel_id: channelId,
          icon: "ic_notification_airmate",
          tag: String(dedupeKey || "").slice(0, 64),
          visibility: "PRIVATE",
          default_sound: true,
        },
      },
    },
  };
}

async function sendSingleFcmMessage({
  endpoint,
  accessToken,
  payload,
  fetchFn,
  allowQuickRetry = true,
}) {
  const attemptSend = async () => {
    const res = await fetchFn(endpoint, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    });
    if (res.ok) {
      return { success: true, isInvalidToken: false, isRetryable: false, errorCode: null };
    }
    let body = null;
    try {
      body = await res.json();
    } catch {
      body = null;
    }
    const classified = classifyFcmError(res.status, body);
    return {
      success: false,
      isInvalidToken: classified.isInvalidToken,
      isRetryable: classified.isRetryable,
      errorCode: classified.errorCode,
    };
  };

  let outcome = await attemptSend();
  if (!outcome.success && outcome.isRetryable && allowQuickRetry) {
    outcome = await attemptSend();
  }
  return outcome;
}

/**
 * Sends to multiple device tokens with bounded concurrency (Free plan safe).
 */
export async function sendFcmMulticast({
  projectId,
  accessToken,
  tokenEntries,
  record,
  channelId,
  dedupeKey,
  fetchFn = fetch,
  maxConcurrency = MAX_CONCURRENT_SENDS,
}) {
  const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(
    projectId
  )}/messages:send`;

  const results = new Array(tokenEntries.length);
  const limit = Math.max(1, Math.min(maxConcurrency, MAX_CONCURRENT_SENDS));
  let cursor = 0;

  async function worker() {
    while (cursor < tokenEntries.length) {
      const idx = cursor;
      cursor += 1;
      const entry = tokenEntries[idx];
      const payload = buildFcmHttpV1Message({
        token: entry.token,
        record,
        channelId,
        dedupeKey,
      });
      try {
        const res = await sendSingleFcmMessage({
          endpoint,
          accessToken,
          payload,
          fetchFn,
          allowQuickRetry: tokenEntries.length <= 3,
        });
        results[idx] = { docId: entry.docId, ...res };
      } catch {
        results[idx] = {
          docId: entry.docId,
          success: false,
          isInvalidToken: false,
          isRetryable: true,
          errorCode: "NETWORK_ERROR",
        };
      }
    }
  }

  const workers = [];
  const workerCount = Math.min(limit, tokenEntries.length);
  for (let i = 0; i < workerCount; i += 1) {
    workers.push(worker());
  }
  await Promise.all(workers);

  const staleDocIds = results.filter((r) => !r.success && r.isInvalidToken).map((r) => r.docId);
  const successCount = results.filter((r) => r.success).length;
  const failureCount = results.length - successCount;
  const hadRetryableFailure = results.some((r) => !r.success && r.isRetryable);
  const errorCodes = [
    ...new Set(
      results
        .filter((r) => !r.success && typeof r.errorCode === "string" && r.errorCode)
        .map((r) => r.errorCode.replace(/[^A-Z0-9_]/gi, "_").slice(0, 48))
    ),
  ];

  return {
    successCount,
    failureCount,
    staleDocIds,
    hadRetryableFailure,
    errorCodes,
  };
}
