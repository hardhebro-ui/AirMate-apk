# AirMate — Google-Native Backend Migration Guide

This guide documents the migration from the existing Cloudflare Worker (`cloudflare/airmate-notification-worker/`) to Google-native infrastructure inside `functions/` (Firebase Cloud Functions Gen 2, Firebase Auth, Cloud Firestore, FCM, Cloud Tasks, Cloud Scheduler, Cloud Logging).

> **Email Status**: Email delivery is intentionally **disabled** (`EMAIL_DISABLED`) in this migration. No third-party email provider (Resend, SendGrid, Mailgun, etc.), Gmail API, Apps Script, or SMTP is configured. All deletion/restoration responses and Android UI honestly report `EMAIL_DISABLED`.

> **Safety Status**: All destructive flags default strictly to disabled / dry-run in `functions/config.js` and `functions/index.js`:
> - `ACCOUNT_DELETION_GRACE_ENABLED = false`
> - `ACCOUNT_DELETION_PROCESSING_ENABLED = false`
> - `ACCOUNT_DELETION_DRY_RUN = true`
> - `ACCOUNT_DELETION_GRACE_DAYS = 7`
> - `CANCELLED_EVENT_CLEANUP_ENABLED = false`
> - `CLEANUP_DRY_RUN = true`
> - `CANCELLED_EVENT_RETENTION_DAYS = 30`

## 1. Old-to-New Architecture Mapping

| Responsibility | Old (Cloudflare Worker) | New (Google-Native, `functions/`) |
| --- | --- | --- |
| HTTP API runtime | Cloudflare Worker (`src/index.js`) | Cloud Functions Gen 2 `onRequest` (`airmateApi`, Node 22) |
| Firebase ID token verification | Custom JWKS REST (`src/firebaseAuth.js`) | Firebase Admin SDK `getAuth().verifyIdToken(token, true)` (with revocation check) |
| Service account OAuth & JWT | Custom WebCrypto JWT (`src/googleOAuth.js`) | Google Application Default Credentials (ADC) + least-privilege runtime SA |
| Firestore reads/writes/transactions | Custom REST wrapper (`src/firestoreRest.js`) | Firebase Admin SDK `getFirestore()` native transactions & cursor queries |
| Firebase Auth lookup/delete | Custom Identity Toolkit REST (`src/firebaseAdminAuth.js`) | Firebase Admin SDK `getAuth().getUser()` / `deleteUser()` |
| FCM push delivery | Custom HTTP v1 (`src/fcm.js`) | Firebase Admin SDK `getMessaging().sendEachForMulticast()` |
| 7-day deletion execution | Hourly Cron scanning Firestore | Cloud Tasks `onTaskDispatched` (`processAccountDeletionTask`) scheduled at exact deadline + continuation chaining |
| Missed/expired-lease recovery | Hourly Cron | Cloud Scheduler `0 * * * *` UTC (`reconcileAccountDeletions`) |
| Cancelled-event cleanup | Daily Cron `0 3 * * *` | Cloud Scheduler `0 3 * * *` UTC (`cleanupCancelledEvents`) |
| Email sending / outbox / reminders | `src/emailProvider.js` + `emailOutbox` | **Removed / Disabled** (`disabledEmailNotifier` seam returning `EMAIL_DISABLED`) |
| Logging & observability | Worker console logs | Cloud Logging structured JSON (`firebase-functions/logger`, no tokens/secrets) |

Existing Build 03G Firestore triggers (`onConversationMessageCreated`, `onEventAttendeeWritten`, `onEventUpdated`, `onEventCommentCreated`, `onMeetingWritten`, `onFriendshipCreated`, `onPostLikeCreated`, `onReportCreated`, `onMeetupReminderTick`) remain exported and automatically benefit from `PENDING`/`PROCESSING` suppression in `functions/notificationCore.js`.

## 2. Migrated HTTP Routes

All routes preserve exact compatibility with the Android app (`NotificationDispatchLogic.kt`):

- `GET /health`
- `POST /v1/notifications/dispatch` (all 15 allowlisted event types)
- `POST /v1/notifications/test` (self-only, 1/minute bucket dedupe)
- `POST /v1/account/deletion/request` (empty JSON body `{}`; strict recent `auth_time <= 900s`)
- `GET /v1/account/deletion/status`
- `POST /v1/account/deletion/cancel` (empty JSON body `{}`; atomic `PENDING -> RESTORED` before deadline)
- `POST /v1/account/cleanup` (retired; always returns `410 GONE` with `GRACE_PERIOD_REQUIRED`)

> **Important URL format for Android**: When cutting over later, set `AIRMATE_NOTIFICATION_WORKER_URL` to the **Cloud Run base URL** (e.g., `https://airmateapi-<hash>-uc.a.run.app`, origin-only with NO path suffix), NOT the `cloudfunctions.net/<functionName>` path URL, because `NotificationDispatchLogic.normalizeWorkerBaseUrl()` intentionally requires an origin-only HTTPS URL.

## 3. Google Cloud & Firebase APIs to Enable (`project-life-1066c`)

- Cloud Functions API (`cloudfunctions.googleapis.com`)
- Cloud Run Admin API (`run.googleapis.com`)
- Cloud Build API (`cloudbuild.googleapis.com`)
- Artifact Registry API (`artifactregistry.googleapis.com`)
- Cloud Tasks API (`cloudtasks.googleapis.com`)
- Cloud Scheduler API (`cloudscheduler.googleapis.com`)
- Eventarc API (`eventarc.googleapis.com`)
- Firebase Management API (`firebase.googleapis.com`)
- Cloud Firestore API (`firestore.googleapis.com`)
- Identity Toolkit API (`identitytoolkit.googleapis.com`)
- Firebase Cloud Messaging API (`fcm.googleapis.com`)
- Cloud Logging API (`logging.googleapis.com`)
- IAM Credentials API (`iamcredentials.googleapis.com`, for GitHub Workload Identity Federation)

## 4. Recommended Least-Privilege IAM & Service Accounts

1. **Functions Runtime Service Account** (e.g., `airmate-functions-runtime@project-life-1066c.iam.gserviceaccount.com`):
   - `roles/datastore.user` (Firestore read/write/transactions)
   - `roles/firebaseauth.admin` (Auth lookup & deletion on `AUTH_USER` stage only)
   - `roles/cloudtasks.enqueuer` (enqueue deletion & continuation tasks via Firebase `onTaskDispatched`)
   - `roles/iam.serviceAccountUser` (`iam.serviceAccounts.actAs`) on itself so `getFunctions().taskQueue(...).enqueue()` can mint OIDC-authenticated tasks
   - `roles/firebasecloudmessaging.admin` (FCM multicast delivery, chunked to <= 500 tokens/call)
   - `roles/logging.logWriter` (Cloud Logging)
   - `roles/run.invoker` (on `processAccountDeletionTask` Cloud Run service for Cloud Tasks OIDC delivery)
   - **Note**: By default in Firebase Functions Gen 2, `functions/index.js` uses the project default compute SA unless `serviceAccount` is explicitly configured on each function. Before enabling least-privilege SA separation in production, assign dedicated runtime SAs per function group (`airmateApi`, `processAccountDeletionTask`, schedulers).
2. **Cloud Tasks Service Agent** (`service-<PROJECT_NUMBER>@gcp-sa-cloudtasks.iam.gserviceaccount.com`):
   - `roles/iam.serviceAccountTokenCreator` on the OIDC service account used by `onTaskDispatched` (must be verified if using a custom runtime SA).
3. **GitHub Actions Deploy Service Account** (via Workload Identity Federation — **no long-lived JSON keys needed**):
   - `roles/firebase.developAdmin` (or scoped `cloudfunctions.admin`, `datastore.indexAdmin`, `firebaserules.admin`, `cloudscheduler.admin`, `cloudtasks.admin`)
   - `roles/iam.serviceAccountUser` on the runtime SA
   - `roles/artifactregistry.writer` & `roles/cloudbuild.builds.editor`

## 5. GitHub Actions Secrets & Variables

- **New workflow** (`.github/workflows/deploy-airmate-google-backend.yml`) is **manual-only** (`workflow_dispatch:`), uses `npm ci` + `verify-sdk`, and requires `confirm_project_id == "project-life-1066c"` for any non-`verify_only` run.
  - `GCP_WORKLOAD_IDENTITY_PROVIDER` (secret) — Workload Identity Pool Provider resource name
  - `GCP_DEPLOY_SERVICE_ACCOUNT` (secret) — deploy service account email
- **Existing Android release workflow** (`.github/workflows/airmate-release.yml`) stays automatic on every push to `main`.
  - Keep `AIRMATE_NOTIFICATION_WORKER_URL` pointing to the existing Cloudflare Worker until the Google backend is deployed and verified.
- **Existing Worker workflow** (`.github/workflows/deploy-airmate-notification-worker.yml`) remains manual-only (`workflow_dispatch:`).

## 6. Firestore Indexes & Rules

- `firestore.indexes.json` now contains **12 composite indexes** (all 9 existing production indexes + `accountDeletionRequests (status ASC, scheduledDeletionAt ASC)` + `emailOutbox (status ASC, nextAttemptAt ASC)` + `meetings (status ASC, expiresAt ASC)` for `onMeetupReminderTick`) and **2 `fieldOverrides`** (`comments.authorId`, `likes.userId`).
- `accountDeletionRequests` and `emailOutbox` remain strictly server-only in `firestore.rules` (clients have zero read/write access).

## 7. Billing, Quotas & Cost Controls (10,000+ Users)

- Cloud Functions Gen 2, Cloud Tasks, Cloud Scheduler, Cloud Build, and Artifact Registry require the **Firebase Blaze (pay-as-you-go)** plan.
- **Do not assume zero cost or guaranteed 10,000+ user capacity without load-test evidence.** Configure **Google Cloud Budget Alerts** (e.g., $10 / $25 / $50) before deploying, review `maxInstances` caps (`airmateApi: 40`, `processAccountDeletionTask: 10`, schedulers: `1`), and enable Artifact Registry cleanup policies for old container images.

## 8. Staged Production Deployment Sequence

1. Upgrade `project-life-1066c` to Blaze plan and set Budget Alerts.
2. Enable the APIs listed in Section 3.
3. Configure Workload Identity Federation and IAM roles (Section 4) and add the two GitHub secrets (Section 5).
4. Run `.github/workflows/deploy-airmate-google-backend.yml` with `verify_only`.
5. Deploy `firestore:indexes` and confirm all indexes reach **Enabled** in Firebase Console.
6. Deploy `firestore:rules`.
7. Deploy `functions:airmateApi` (all deletion/cleanup flags remain `false` / `dry-run: true`).
8. Verify `GET <cloud-run-service-url>/health` returns `"ok": true` and `"emailStatus": "EMAIL_DISABLED"`.
9. Deploy `functions:tasks_and_schedulers` (`processAccountDeletionTask`, `reconcileAccountDeletions`, `cleanupCancelledEvents`).
10. Verify Cloud Tasks queue `processAccountDeletionTask` and Cloud Scheduler jobs are created in `us-central1`.
11. Smoke test `/v1/notifications/test` and `/v1/account/deletion/status` with a test account before changing `AIRMATE_NOTIFICATION_WORKER_URL`.
12. Only after explicit approval: flip `ACCOUNT_DELETION_GRACE_ENABLED` / `PROCESSING_ENABLED` / `DRY_RUN` in staged steps.

## 9. Rollback Procedure

1. If issues occur after switching `AIRMATE_NOTIFICATION_WORKER_URL` to the Cloud Run URL, revert `AIRMATE_NOTIFICATION_WORKER_URL` back to the existing Cloudflare Worker URL and re-run `.github/workflows/airmate-release.yml`.
2. Both backends share the exact same Firestore schema (`accountDeletionRequests`, `notifications`, `notificationDeliveryLogs`) and deterministic SHA-256 `dedupeKey`, so rollback preserves all pending deletion requests and prevents duplicate notifications.
3. Pause `reconcileAccountDeletions` and `cleanupCancelledEvents` in Cloud Scheduler (or set `ACCOUNT_DELETION_PROCESSING_ENABLED=false` / `ACCOUNT_DELETION_DRY_RUN=true`) to halt background jobs immediately without deleting any user data.
