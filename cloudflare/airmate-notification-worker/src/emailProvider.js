/**
 * Server-side transactional email provider abstraction for AirMate account deletion lifecycle.
 *
 * Security & honesty invariants:
 *   - NEVER hardcodes API keys or sender credentials.
 *   - NEVER fakes email delivery when unconfigured (returns NOT_CONFIGURED).
 *   - NEVER includes passwords, tokens, session secrets, or unauthenticated restore links.
 *   - Escapes all interpolated template text in HTML output.
 */

const RESEND_API_URL = "https://api.resend.com/emails";
const SIMPLE_EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export const EMAIL_TEMPLATES = Object.freeze({
  DELETION_REQUESTED: "DELETION_REQUESTED",
  DELETION_REMINDER_24H: "DELETION_REMINDER_24H",
  ACCOUNT_RESTORED: "ACCOUNT_RESTORED",
  ACCOUNT_DELETED: "ACCOUNT_DELETED",
});

export function isValidEmailAddress(value) {
  if (typeof value !== "string") return false;
  const trimmed = value.trim();
  return trimmed.length >= 5 && trimmed.length <= 254 && SIMPLE_EMAIL_REGEX.test(trimmed);
}

export function escapeHtml(value) {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function formatUtcDateTime(isoString) {
  if (typeof isoString !== "string") return "Unavailable";
  const ms = Date.parse(isoString);
  if (!Number.isFinite(ms)) return "Unavailable";
  const d = new Date(ms);
  const year = d.getUTCFullYear();
  const month = d.toLocaleString("en-US", { month: "long", timeZone: "UTC" });
  const day = d.getUTCDate();
  const hours = String(d.getUTCHours()).padStart(2, "0");
  const minutes = String(d.getUTCMinutes()).padStart(2, "0");
  return `${month} ${day}, ${year} at ${hours}:${minutes} UTC`;
}

function wrapHtmlLayout(heading, paragraphs) {
  const bodyHtml = paragraphs
    .map(
      (p) =>
        `<p style="margin:0 0 14px;font-size:15px;line-height:1.55;color:#1f2937;">${escapeHtml(p)}</p>`
    )
    .join("");
  return [
    "<!doctype html>",
    '<html lang="en"><body style="margin:0;padding:24px;background:#f4f6f8;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,Arial,sans-serif;">',
    '<div style="max-width:560px;margin:0 auto;background:#ffffff;border-radius:12px;padding:28px;border:1px solid #e5e7eb;">',
    `<div style="font-size:13px;font-weight:600;letter-spacing:0.06em;color:#4f46e5;margin-bottom:8px;">AIRMATE</div>`,
    `<h1 style="margin:0 0 16px;font-size:21px;line-height:1.3;color:#111827;">${escapeHtml(heading)}</h1>`,
    bodyHtml,
    '<hr style="border:none;border-top:1px solid #e5e7eb;margin:20px 0 14px;" />',
    '<p style="margin:0;font-size:12px;line-height:1.5;color:#6b7280;">This is an automated security notice for your AirMate account. We never ask for your password or include one-click unauthenticated links in account deletion emails.</p>',
    "</div></body></html>",
  ].join("");
}

/**
 * Renders both HTML and plain-text templates for each lifecycle event.
 */
export function renderLifecycleEmail(templateKey, data = {}) {
  switch (templateKey) {
    case EMAIL_TEMPLATES.DELETION_REQUESTED: {
      const deadline = formatUtcDateTime(data.scheduledDeletionAt);
      const subject = "AirMate account deletion scheduled";
      const lines = [
        "We received a request to delete your AirMate account.",
        `Your account is scheduled for permanent deletion on ${deadline}.`,
        "Your profile, posts, events, and login remain intact during this 7-day grace period, though normal app access is paused.",
        "Changed your mind? Open the AirMate app and sign in with your account before the deadline to restore it immediately.",
        "If you did not request this deletion, sign in to AirMate right away, restore your account, and change your password.",
      ];
      return {
        subject,
        text: `${subject}\n\n${lines.join("\n\n")}\n`,
        html: wrapHtmlLayout(subject, lines),
      };
    }

    case EMAIL_TEMPLATES.DELETION_REMINDER_24H: {
      const deadline = formatUtcDateTime(data.scheduledDeletionAt);
      const subject = "Reminder: AirMate account deletion in less than 24 hours";
      const lines = [
        `Your AirMate account is scheduled to be permanently deleted on ${deadline}.`,
        "Once this deadline passes, your account login and personal data will be permanently removed and cannot be recovered.",
        "To keep your account, open the AirMate app and sign in before the deadline, then choose Restore My Account.",
      ];
      return {
        subject,
        text: `${subject}\n\n${lines.join("\n\n")}\n`,
        html: wrapHtmlLayout("Final reminder before account deletion", lines),
      };
    }

    case EMAIL_TEMPLATES.ACCOUNT_RESTORED: {
      const restoredAt = formatUtcDateTime(data.restoredAt);
      const subject = "Your AirMate account has been restored";
      const lines = [
        `Your pending account deletion request was cancelled on ${restoredAt}.`,
        "Your AirMate account, profile, and data remain intact and normal access has been restored.",
        "If you did not authorize this restoration, please secure your account immediately by changing your password.",
      ];
      return {
        subject,
        text: `${subject}\n\n${lines.join("\n\n")}\n`,
        html: wrapHtmlLayout("Account restored", lines),
      };
    }

    case EMAIL_TEMPLATES.ACCOUNT_DELETED: {
      const completedAt = formatUtcDateTime(data.completedAt);
      const subject = "Your AirMate account has been permanently deleted";
      const lines = [
        `Your AirMate account and associated personal data were permanently deleted on ${completedAt}.`,
        "Your sign-in credentials have been removed. Shared safety records and other members' conversations remain preserved in accordance with platform policy.",
        "Thank you for using AirMate.",
      ];
      return {
        subject,
        text: `${subject}\n\n${lines.join("\n\n")}\n`,
        html: wrapHtmlLayout("Account permanently deleted", lines),
      };
    }

    default: {
      const err = new Error(`Unsupported email template: ${String(templateKey)}`);
      err.errorCode = "INVALID_EMAIL_TEMPLATE";
      throw err;
    }
  }
}

function isValidSenderAddress(value) {
  if (typeof value !== "string") return false;
  const trimmed = value.trim();
  if (!trimmed || trimmed.length > 320) return false;
  if (isValidEmailAddress(trimmed)) return true;
  const angleMatch = trimmed.match(/^[^<>]{1,120}<\s*([^<>]+)\s*>$/);
  return Boolean(angleMatch && isValidEmailAddress(angleMatch[1]));
}

export function getEmailProviderConfig(env = {}) {
  const provider = String(env.EMAIL_PROVIDER || "").trim().toLowerCase();
  const apiKey = String(env.EMAIL_API_KEY || "").trim();
  const fromAddress = String(env.EMAIL_FROM_ADDRESS || "").trim();
  const replyTo = String(env.EMAIL_REPLY_TO || "").trim();

  if (!provider) {
    return { configured: false, provider: null, reason: "EMAIL_PROVIDER_UNSET" };
  }
  if (provider !== "resend") {
    return { configured: false, provider, reason: "EMAIL_PROVIDER_UNSUPPORTED" };
  }
  if (!apiKey) {
    return { configured: false, provider, reason: "EMAIL_API_KEY_UNSET" };
  }
  if (!fromAddress) {
    return { configured: false, provider, reason: "EMAIL_FROM_ADDRESS_UNSET" };
  }
  if (!isValidSenderAddress(fromAddress)) {
    return { configured: false, provider, reason: "EMAIL_FROM_ADDRESS_INVALID" };
  }
  return {
    configured: true,
    provider,
    apiKey,
    fromAddress,
    replyTo: isValidEmailAddress(replyTo) ? replyTo : null,
    reason: null,
  };
}

/**
 * Secret-safe readiness summary for preflight diagnostics. Never exposes credentials.
 */
export function inspectEmailReadiness(env = {}) {
  const cfg = getEmailProviderConfig(env);
  const rawDry = String(env.ACCOUNT_DELETION_EMAIL_DRY_RUN ?? "true").trim().toLowerCase();
  const emailDryRun = rawDry !== "false" && rawDry !== "0" && rawDry !== "no";
  return {
    configured: cfg.configured,
    provider: cfg.provider,
    hasApiKey: Boolean(String(env.EMAIL_API_KEY || "").trim()),
    hasFromAddress: Boolean(String(env.EMAIL_FROM_ADDRESS || "").trim()),
    hasReplyTo: Boolean(String(env.EMAIL_REPLY_TO || "").trim()),
    emailDryRun,
    reason: cfg.reason,
  };
}

/**
 * Sends a lifecycle notification email through the configured provider.
 * Returns { outcome: "SENT"|"NOT_CONFIGURED"|"RETRYABLE_ERROR"|"PERMANENT_ERROR", retryable, errorCode, providerMessageId? }.
 */
export async function sendLifecycleEmail({
  env = {},
  toEmail,
  templateKey,
  data = {},
  idempotencyKey,
  fetchFn = fetch,
}) {
  if (!isValidEmailAddress(toEmail)) {
    return {
      outcome: "PERMANENT_ERROR",
      retryable: false,
      errorCode: "INVALID_RECIPIENT_EMAIL",
    };
  }

  const config = getEmailProviderConfig(env);
  if (!config.configured) {
    return {
      outcome: "NOT_CONFIGURED",
      retryable: true,
      errorCode: config.reason || "EMAIL_PROVIDER_NOT_CONFIGURED",
    };
  }

  const rendered = renderLifecycleEmail(templateKey, data);
  const payload = {
    from: config.fromAddress,
    to: [toEmail.trim().toLowerCase()],
    subject: rendered.subject,
    text: rendered.text,
    html: rendered.html,
    ...(config.replyTo ? { reply_to: config.replyTo } : {}),
  };

  let res;
  try {
    res = await fetchFn(RESEND_API_URL, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${config.apiKey}`,
        "Content-Type": "application/json",
        ...(idempotencyKey ? { "Idempotency-Key": String(idempotencyKey).slice(0, 200) } : {}),
      },
      body: JSON.stringify(payload),
    });
  } catch {
    return {
      outcome: "RETRYABLE_ERROR",
      retryable: true,
      errorCode: "EMAIL_NETWORK_ERROR",
    };
  }

  if (res.ok) {
    let providerMessageId = null;
    try {
      const json = await res.json();
      if (json && typeof json.id === "string") {
        providerMessageId = json.id.slice(0, 128);
      }
    } catch {
      // Optional message id
    }
    return {
      outcome: "SENT",
      retryable: false,
      errorCode: null,
      providerMessageId,
    };
  }

  const retryable = res.status === 429 || res.status >= 500;
  return {
    outcome: retryable ? "RETRYABLE_ERROR" : "PERMANENT_ERROR",
    retryable,
    errorCode: `EMAIL_HTTP_${res.status}`,
  };
}
