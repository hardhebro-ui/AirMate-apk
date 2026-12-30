# AirMate Cloudflare Workers Free Setup Guide (Build 03H)

This guide covers the **one-time manual steps** to deploy AirMate's trusted push-notification backend on **Cloudflare Workers Free**, keeping Firebase permanently on the **Spark (free) plan**.

> **Security notice:** Never paste your service-account JSON private key or Cloudflare API token into chat, source code, Gradle files, or commits. Store them strictly in GitHub Actions Secrets.

---

## Architecture Summary

- **Firebase plan:** Spark (free) — Firestore + Auth + FCM HTTP v1.
- **Trusted notification backend:** Cloudflare Workers Free (`cloudflare/airmate-notification-worker/`).
- **No Firebase Cloud Functions** are deployed or required for production notifications.
- **No paid Cloudflare services** (no D1, Durable Objects, Queues, or paid Workers plans).

### Cloudflare Workers Free Limits (Hard Operational Constraints)

- **100,000 requests/day**
- **10 ms CPU time/invocation**
- **50 subrequests/invocation**
- **Max 5 Cron Triggers/account** (none enabled in this build)

If the daily free quota is reached, Cloudflare returns HTTP `429` / `1027` until reset; AirMate's Android client still completes every Firestore write normally and backs off via WorkManager without breaking chat, RSVPs, meetups, or feed actions. Cloudflare Free limits and terms may change over time, so treat this as a free-tier budget rather than an unlimited guarantee.

Official docs:
- [Cloudflare Workers Pricing & Limits](https://developers.cloudflare.com/workers/platform/limits/)
- [Firebase Cloud Messaging HTTP v1 API](https://firebase.google.com/docs/cloud-messaging/send-message)

---

## Step 1 — Create or Access a Cloudflare Account (Workers Free)

1. Go to [dash.cloudflare.com](https://dash.cloudflare.com/) and sign in or create an account.
2. In the left sidebar, open **Workers & Pages**.
3. Confirm your account is on the **Workers Free** plan (do **not** select a paid plan).
4. Choose a `workers.dev` subdomain if prompted (for example, `yourname.workers.dev`).

## Step 2 — Locate Your Cloudflare Account ID

1. In [dash.cloudflare.com](https://dash.cloudflare.com/), select **Workers & Pages** (or any account overview page).
2. On the right-hand sidebar, find **Account ID** and click **Copy**.
3. Save this temporarily to paste into GitHub Secrets in Step 7.

Docs: [Find your Account ID](https://developers.cloudflare.com/fundamentals/setup/find-account-and-zone-ids/)

## Step 3 — Create a Narrowly Scoped Cloudflare API Token

1. Go to **My Profile** (top-right avatar) → **API Tokens**.
2. Click **Create Token** → find **Edit Cloudflare Workers** → click **Use template**.
3. Under **Permissions**, keep only the minimum Workers deployment permissions:
   - `Account` → `Workers Scripts` → `Edit`
   - `Account` → `Account Settings` → `Read` (if required by Wrangler)
4. Under **Account Resources**, select **Include** → **your specific account**.
5. Click **Continue to summary** → **Create Token** and copy it immediately (Cloudflare shows it only once).

Docs: [Cloudflare API Tokens](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/)

## Step 4 — Create a Dedicated Google Cloud Service Account

1. Open [Google Cloud Console IAM](https://console.cloud.google.com/iam-admin/serviceaccounts?project=project-life-1066c).
2. Verify the selected project is **`project-life-1066c`** (number `520927243653`).
3. Click **+ Create Service Account**.
4. Name: `airmate-notification-worker`
5. Description: `Trusted Cloudflare Worker backend for AirMate FCM HTTP v1 and Firestore REST`
6. Click **Create and Continue**.

## Step 5 — Assign Minimum Necessary IAM Roles

Assign only these roles to `airmate-notification-worker`:

1. **`Cloud Datastore User`** (`roles/datastore.user`)
   - Allows Firestore REST reads/writes to validate source events, read device tokens/preferences, write notification documents/delivery logs, and prune invalid tokens.
   - *(Note: Service-account access bypasses Firestore Security Rules, which is why the Worker enforces strict Firebase ID token verification, fixed allowlisted paths, and full source-document checks.)*
2. **`Firebase Cloud Messaging API Admin`** (`roles/firebasecloudmessaging.admin`) — or a custom role containing only `cloudmessaging.messages.create`.
   - Allows sending push notifications through FCM HTTP v1.

Click **Continue** → **Done**.

Docs:
- [Firestore IAM Roles](https://firebase.google.com/docs/firestore/security/iam)
- [FCM HTTP v1 Authorization](https://firebase.google.com/docs/cloud-messaging/auth-server)

## Step 6 — Generate the Private JSON Key Securely

1. In the Service Accounts list, click `airmate-notification-worker`.
2. Open the **Keys** tab → **Add Key** → **Create new key**.
3. Select **JSON** → **Create**.
4. The key downloads to your computer. Keep it private, upload it directly into GitHub Secrets in Step 7, and **delete the local copy** afterward if you no longer need it.

## Step 7 — Add the Three GitHub Repository Secrets

1. Open your GitHub repository: **`https://github.com/hardhebro-ui/AirMate-apk`**
2. Go to **Settings** → **Secrets and variables** → **Actions** → **Secrets** tab.
3. Add these three **Repository secrets**:

| Secret name | Value |
| --- | --- |
| `CLOUDFLARE_ACCOUNT_ID` | Your Cloudflare Account ID from Step 2 |
| `CLOUDFLARE_API_TOKEN` | Your scoped API token from Step 3 |
| `AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON` | Full raw JSON contents of the key file downloaded in Step 6 |

> **Never** add these secrets to Android `.env`, `BuildConfig`, or repository files.

## Step 8 — Run the Worker Deployment Workflow

1. In GitHub, open the **Actions** tab.
2. Select **Deploy AirMate Notification Worker (Cloudflare Free)**.
3. Click **Run workflow** (branch `main`).
4. The workflow runs syntax checks, unit tests, validates secret presence, deploys the Worker, and securely uploads `AIRMATE_FIREBASE_SERVICE_ACCOUNT_JSON` via `wrangler secret put`.
5. Note your deployed Worker URL (for example: `https://airmate-notification-worker.<your-subdomain>.workers.dev`).

## Step 9 — Save the Public Worker URL & Verify Health

1. Verify the Worker is live by opening:
   `https://<your-worker-url>/health`
   Expected response:
   ```json
   {
     "ok": true,
     "service": "airmate-notification-worker",
     "project": "project-life-1066c"
   }
   ```
2. In GitHub → **Settings** → **Secrets and variables** → **Actions** → **Variables** tab (non-secret), add:
   - Name: `AIRMATE_NOTIFICATION_WORKER_URL`
   - Value: `https://airmate-notification-worker.<your-subdomain>.workers.dev`
3. In local/AI Studio builds, set the same public HTTPS URL as `AIRMATE_NOTIFICATION_WORKER_URL` in `.env` (never any secret keys).

*(Note: `.github/workflows/airmate-release.yml` is intentionally untouched to protect your existing working APK release pipeline. To pass the non-secret `AIRMATE_NOTIFICATION_WORKER_URL` GitHub variable into CI APKs, you can later append `AIRMATE_NOTIFICATION_WORKER_URL=${{ vars.AIRMATE_NOTIFICATION_WORKER_URL }}` to `.env` inside the build workflow or configure it directly in your build environment.)*

---

## Step 10 — What Works Automatically vs. Needs Scheduling

**Initiated immediately by Android client actions (verified server-side by the Worker):**
- `CHAT_MESSAGE` (new 1:1 DM)
- `EVENT_JOIN` (instant join or approval request)
- `EVENT_LEAVE` (attendee left event)
- `EVENT_RSVP_STATUS` (host approved/declined RSVP)
- `EVENT_UPDATED` / `EVENT_CANCELLED` (host updates/cancels event; bounded attendee fan-out for Free plan budget)
- `EVENT_INVITATION` / `EVENT_INVITATION_RESPONSE` (private event invite & response)
- `EVENT_COMMENT` (new event memory comment)
- `MEETUP_REQUEST` / `MEETUP_STATUS` (request, accept, decline, start, cancel, expire)
- `FRIENDSHIP_VERIFIED` (verified only after mutual meetup completion)
- `POST_LIKE` (feed post like, self-likes excluded)
- `SAFETY_REPORT_ACK` (non-confidential confirmation to reporter)

**Not scheduled on Cloudflare Workers yet:**
- Approaching **meetup time reminders** (mentioned as a Cloud Functions scheduled job in Build 03G) require a server-side schedule plus a Firestore composite index on `meetings(status, expiresAt)`.
- **Feed post comments** do not yet exist in the AirMate client schema or Firestore rules.

## Scheduled Cancelled-Event Cleanup (Task 6 — Disabled / Dry-Run by Default)

A daily Cloudflare Cron Trigger (`0 3 * * *` — 1 of 5 allowed on Workers Free) is configured in `wrangler.toml` to clean up `CANCELLED` events **after** a configurable retention period without deleting safety reports, unrelated events, conversations, friendships, or user profiles.

| Variable (`wrangler.toml` `[vars]`) | Default | Purpose |
| --- | --- | --- |
| `CANCELLED_EVENT_RETENTION_DAYS` | `"30"` | Retention window (1–3650 days) after server-controlled `cancelledAt` |
| `CANCELLED_EVENT_CLEANUP_ENABLED` | `"false"` | Master switch; when `"false"`, the Cron handler exits immediately with 0 Firestore calls |
| `CLEANUP_DRY_RUN` | `"true"` | Reports eligible events/children/batches without deleting any documents |

- **Subrequest budget:** Capped at `40` subrequests/run (leaving headroom below Workers Free's 50-subrequest limit). Progress and a distributed lease lock live in `maintenanceState/cancelledEventCleanup` so large events and backlogs resume cleanly across runs.
- **Required Firestore indexes** (defined in `firestore.indexes.json`, deploy only when approved):
  - `events`: `(status ASC, cancelledAt ASC)`
  - `notifications`: `(targetType ASC, targetId ASC)`
- **Activation order:** Deploy updated `firestore.rules` + `firestore.indexes.json` → deploy Worker with `CLEANUP_DRY_RUN = "true"` and `CANCELLED_EVENT_CLEANUP_ENABLED = "true"` to inspect dry-run logs → only then set `CLEANUP_DRY_RUN = "false"` after explicit approval.
- **Legacy immediate deletion endpoint retired:** `POST /v1/account/cleanup` now returns HTTP `410 Gone` (`GRACE_PERIOD_REQUIRED`) so older clients cannot bypass the 7-day recovery window.

## 7-Day Account Deletion Grace Period & Recovery (Disabled / Dry-Run by Default)

AirMate uses a server-authoritative **7-day grace period** backed by Cloudflare Workers Free and an hourly Cron Trigger (`0 * * * *` — 2 of 5 free triggers allowed on Workers Free, alongside the existing `0 3 * * *` cancelled-event cleanup trigger).

### 1. Required Google Cloud IAM Role

In addition to `Cloud Datastore User` and `Firebase Cloud Messaging API Admin`, grant the `airmate-notification-worker` service account:
- **`Firebase Authentication Admin`** (`roles/firebaseauth.admin`) — required for both `lookupAuthUser` (authoritative email lookup during `POST /v1/account/deletion/request`, with no silent ID-token fallback) and `deleteAuthUser` (strictly at the final `AUTH_USER` cleanup stage after Firestore cleanup completes).

### 2. Required Transactional Email Provider (Resend) & `ACCOUNT_DELETION_EMAIL_DRY_RUN`

Lifecycle emails (`DELETION_REQUESTED`, `DELETION_REMINDER_24H`, `ACCOUNT_RESTORED`, `ACCOUNT_DELETED`) are persisted in the server-only `emailOutbox` collection with deduplication and safe retry handling.

- When `ACCOUNT_DELETION_EMAIL_DRY_RUN = "true"` (the safe default), outbox entries record `status: "DRY_RUN"` and **no live emails are sent** (never marked `SENT`).
- When `ACCOUNT_DELETION_EMAIL_DRY_RUN = "false"`, `POST /v1/account/deletion/request` requires valid email configuration and returns HTTP `503` (retryable) if Resend is missing or invalid. Outbox rows that see `NOT_CONFIGURED` stay in `status: "WAITING_FOR_CONFIGURATION"` without consuming retry attempts (`attempts` stays `0`) and are picked up automatically once credentials are configured.

To enable live email sending on Cloudflare:
1. Verify your sender domain in Resend (SPF + DKIM DNS records active).
2. Set non-secret Worker variables (in `wrangler.toml` `[vars]` or Cloudflare Dashboard):
   - `EMAIL_PROVIDER = "resend"`
   - `EMAIL_FROM_ADDRESS = "AirMate <noreply@yourdomain.com>"` (must use the verified Resend sender domain)
   - `EMAIL_REPLY_TO = "support@yourdomain.com"` *(optional)*
3. Add the Worker **secret** (never commit, never duplicate into GitHub Actions, and never put in Android `.env`):
   - `EMAIL_API_KEY` (via `wrangler secret put EMAIL_API_KEY` or Cloudflare Dashboard → Workers → Settings → Variables and Secrets)

### 3. Preserved Shared Data & Retention Decisions (`W-8`)

During permanent deletion (after the 7-day grace window expires without recovery):
- **Deleted:** `users/{uid}` and subcollections (`blockedUsers`, `bookmarks`, `fcmTokens`, `notificationPreferences`), `publicProfiles/{uid}`, `profileImages/{uid}`, `userAvailability/{uid}`, `usernames/*`, `notifications/*`, `posts/*` + likes, `activities/*`, `eventMemories/*`, `eventInvitations/*`, solo hosted events, requester-`PENDING` meetings, and finally the Firebase Auth user.
- **Preserved with identity scrubbing:**
  - Shared hosted events retain `hostId` for attendee access while scrubbing `hostName` to `"Deleted member"`, removing `hostPhotoUrl`/`bannerUrl`, and deleting `eventBanners/{eventId}`.
  - Terminal meetings (`COMPLETED`, `CANCELLED`, `DECLINED`, `EXPIRED`) and active meetings transitioned to `DECLINED`/`CANCELLED` are preserved for the other participant while scrubbing only the deleted user's cached `requesterName`/`hostName` to `"Deleted member"`.
  - Verified `friendships` documents and UIDs are preserved while scrubbing only the deleted user's cached `requesterName`/`recipientName` to `"Deleted member"`.
- **Preserved untouched:** `conversations` and `messages` (so other participants' conversation history stays intact; custom titles and message text are untouched) and `reports` (safety/moderation audit records).

### 4. Feature Flags & Safe Defaults (`wrangler.toml` `[vars]`)

| Variable | Default | Purpose |
| --- | --- | --- |
| `CANCELLED_EVENT_RETENTION_DAYS` | `"30"` | Existing cancelled-event retention window (unchanged) |
| `CANCELLED_EVENT_CLEANUP_ENABLED` | `"false"` | Existing cancelled-event cleanup switch (unchanged) |
| `CLEANUP_DRY_RUN` | `"true"` | Existing cancelled-event dry-run switch (unchanged) |
| `ACCOUNT_DELETION_GRACE_ENABLED` | `"false"` | Enables `POST /v1/account/deletion/request` for users |
| `ACCOUNT_DELETION_PROCESSING_ENABLED` | `"false"` | Enables hourly scheduled execution of due deletions & reminders |
| `ACCOUNT_DELETION_DRY_RUN` | `"true"` | Evaluates due jobs without deleting Firestore documents or Auth users |
| `ACCOUNT_DELETION_EMAIL_DRY_RUN` | `"true"` | Independent email dry-run flag; writes `DRY_RUN` outbox state without calling Resend |
| `ACCOUNT_DELETION_GRACE_DAYS` | `"7"` | Server-authoritative grace period length (days) |

### 5. Exact 11-Step Production Deployment Sequence (Do NOT Run `--force`)

Because the updated Android app's mandatory `PendingDeletionGate` **fails closed** when `GET /v1/account/deletion/status` is unreachable or returns `404`, deploy strictly in this order:

1. **Confirm prerequisites:** Verify `roles/firebaseauth.admin` is granted to `airmate-notification-worker`, and verify local tests + build are green.
2. **Deploy Firestore Rules (scoped only):**
   `npx firebase-tools deploy --only firestore:rules --project project-life-1066c`
   *(Enforces server-only access on `accountDeletionRequests` and `emailOutbox` and blocks `PENDING`/`PROCESSING` accounts from normal reads/writes.)*
3. **Deploy Firestore Composite Indexes (non-destructive — NEVER pass `--force`):**
   `npx firebase-tools deploy --only firestore:indexes --project project-life-1066c`
   `firestore.indexes.json` preserves all **9** existing production composite indexes (including the legacy `notifications` `COLLECTION_GROUP` index on `userId ASC, createdAt DESC`) plus the **2** new indexes:
   - `accountDeletionRequests`: `(status ASC, scheduledDeletionAt ASC)`
   - `emailOutbox`: `(status ASC, nextAttemptAt ASC)`
   *(If the Firebase CLI ever prompts to delete any existing production index such as the legacy `notifications` `COLLECTION_GROUP` index, select **No**.)*
4. **Wait for `Enabled`:** In Firebase Console → Firestore → Indexes, confirm both new indexes and all 9 existing indexes show **Enabled**.
5. **Configure optional email secrets (staging/prod readiness):** Set `EMAIL_PROVIDER`, `EMAIL_FROM_ADDRESS`, optional `EMAIL_REPLY_TO`, and Worker secret `EMAIL_API_KEY` (keep `ACCOUNT_DELETION_EMAIL_DRY_RUN = "true"` initially).
6. **Deploy Cloudflare Worker** (via GitHub Action **Deploy AirMate Notification Worker (Cloudflare Free)**) with all account deletion flags still disabled/dry-run. Review the secret-safe email preflight step in the workflow logs.
7. **Verify Worker health & flags:** Open `https://<your-worker-url>/health` and confirm `{ ok: true, service: "airmate-notification-worker", project: "project-life-1066c" }`; confirm `GET /v1/account/deletion/status` returns `{ ok: true, status: "NONE" }` for an active signed-in test user; confirm all deletion and cancelled-event flags remain disabled/dry-run.
8. **Ship the updated Android APK** after Steps 2–7 succeed.
9. **Run physical-device staging tests with a disposable test account** (never the owner's primary account):
   - Request deletion (verify re-auth requirement, confirmation dialog, and `DRY_RUN`/`WAITING_FOR_CONFIGURATION` email honesty).
   - Force-close & relaunch app; verify `PendingDeletionGateScreen` blocks navigation, Back button, and deep links while allowing sign-out.
   - Sign back in with the disposable account; verify recovery prompt restores access to the exact original UID.
   - Test backend-unavailable / offline fail-closed error handling and sign-out path.
10. **Enable grace-period acceptance & dry-run processing:** Flip `ACCOUNT_DELETION_GRACE_ENABLED = "true"`, redeploy, and verify live grace requests + recovery. Then flip `ACCOUNT_DELETION_PROCESSING_ENABLED = "true"` with `ACCOUNT_DELETION_DRY_RUN = "true"` and `ACCOUNT_DELETION_EMAIL_DRY_RUN = "true"` to inspect hourly cron logs.
11. **Enable live permanent deletion & live emails only after explicit owner approval:** After verifying a verified Resend sender test with a disposable account and confirming clean dry-run logs (and keeping `CANCELLED_EVENT_CLEANUP_ENABLED = "false"`, `CLEANUP_DRY_RUN = "true"`, `CANCELLED_EVENT_RETENTION_DAYS = "30"` unchanged), flip `ACCOUNT_DELETION_EMAIL_DRY_RUN = "false"` and `ACCOUNT_DELETION_DRY_RUN = "false"` and redeploy.


## Duplicate Prevention vs. Exactly-Once Delivery

- The Worker prevents **duplicate dispatch** using deterministic SHA-256 `dedupeKey`s, atomic create-only `notificationDeliveryLogs/{dedupeKey}` records, atomic create-only `notifications/{dedupeKey}` records, and `WorkManager` unique work names.
- It does **not** claim strict **exactly-once device delivery**: FCM and Android OS power management may occasionally delay, coalesce, or redeliver a push notification if the device drops connectivity mid-ack.

## Reference Note on Build 03G `functions/`

The existing `functions/` folder from Build 03G is retained for reference and local unit tests only. **Do not** run `firebase deploy --only functions`, and **do not** upgrade Firebase to Blaze.
