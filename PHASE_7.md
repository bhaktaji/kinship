# Phase 7 — Engagement, Onboarding & Community Experience

Status: **implemented.** Backend, database and web app updated; focused P7 integration coverage passes.
Full regression, browser checks and the Playwright suite are recorded in the results section below as
they complete.

## 1. Features

| Capability | Implementation |
|---|---|
| Mandatory onboarding | Server-side `OnboardingRequiredFilter` blocks gated `/v1` routes with `403 ONBOARDING_REQUIRED`; completion is derived from persisted data; `onboarding_step` resumes progress; three-step mobile-first `/onboarding` with photo upload; existing usable profiles grandfathered by `V6`. |
| Group join approval | `join_policy` per group; request with reason and workplace consent; owner applicant cards; transactional approve/reject with row locks; capacity checks; 7-day reapplication cooldown; audit fields; policy switch resolves the queue. |
| Notifications | Persistent rows, unread count, per-item and mark-all read, grouped chat notifications, per-user WebSocket via Redis, click-through to chat/group/event, per-user authorization, idempotent RSVP reminders. |
| Reviews | Attendee-only after the occurrence ends; three 1–5 ratings, feedback, fixed vibe tags, up to four photos; one per occurrence with 7-day editing; reporting; owner moderation; averages, counts, top tags and recent reviews. |
| Images | Profile photos, group banners and review galleries; local disk storage with metadata in PostgreSQL; magic-byte validation; ownership checks; 100-asset limit; 480 px thumbnails; HMAC-signed URLs; defaults in the UI. |

## 2. Files and migrations

- Migrations: `V5__p7_engagement.sql`, `V6__p7_hardening.sql` (moderation, thumbnails, chat batching,
  onboarding grandfathering) and `V7__rsvp_reminders.sql` (reminder idempotency). No applied migration
  was edited.
- Backend: `notification/` (`NotificationService`, repository, controller, publisher, socket handler,
  ticket service, handshake interceptor), `review/`, `image/` (`ImageService`, controller, repository,
  `ImageUrlSigner`), `user/OnboardingRequiredFilter`, extended `user` and `group` services, DTOs and
  repositories, `SecurityConfig`, `WebSocketConfig`, `application.yml` (`app.upload-dir`).
- Frontend: `/onboarding`, `/notifications`, group join-request and policy UI, review form, image
  upload/galleries, `Avatar` photo support, realtime unread badge, register redirect.
- Tests: `EngagementIT` (7 scenarios), `TestOnboarding` helper, updated existing ITs for the
  onboarding gate, `e2e/p7-engagement.spec.ts`, updated Playwright helpers.
- Docs: HLD §14, LLD §11, ERD §7, implementation plan P7, README env/setup, this file, closure record.

## 3. Image storage

- Default: local disk, `app.upload-dir` = `KINSHIP_UPLOAD_DIR` or `./uploads` (git-ignored).
- PostgreSQL stores only ownership, type, keys, content type, size and dimensions (`image_assets`).
- Reads: `GET /v1/images/{id}?exp=&sig=` with a one-hour HMAC signature; unsigned reads require a bearer
  token. Variant `thumb` serves the 480 px JPEG.
- Validation: 5 MB maximum; magic bytes for JPEG/PNG/GIF/WebP; declared content type ignored; decoded
  dimensions required (WebP accepted by signature).
- Production: mount a persistent volume at `KINSHIP_UPLOAD_DIR`, or replace `ImageService` storage with
  object storage; the signed URL contract does not change.

## 4. Verification performed

- `mvn verify`: **BUILD SUCCESS**, 50 tests, 0 failures/errors (25 unit + 25 integration). Integration
  classes: `EngagementIT` 7, `MatchingIT` 6, `GroupsEventsIT` 4, `MessagingIT` 4, `DiscoveryIT` 2,
  `AuthFlowIT` 2. Evidence: `logs/p7-mvn-verify3.log` (`VERIFY_EXIT=0`).
- `EngagementIT` covers the onboarding gate/resume/completion, join approval rules and privacy,
  concurrent approvals, policy switch, notification batching and authorization, reviews and moderation,
  and image validation/signing/ownership.
- `npm run typecheck`, `npm run lint` and `npm run build` pass (`logs/p7-web-build2.log`,
  `BUILD_EXIT=0`).
- Playwright `e2e/p7-engagement.spec.ts` passes (1 test, 33 s, mobile-chromium): onboarding gate,
  approval join by the owner, applicant notification and mark-all-read. Evidence: `logs/p7-e2e5.log`.
- Existing `e2e/e8-auth-session.spec.ts` re-run after the shared helper changes: 4 passed
  (`logs/p7-e2e-e8.log`).
- Runtime smoke on the restarted stack: Flyway at V7, `/readyz` 200, web 200, demo login 200, image
  upload → signed URL 200 `image/png`, signed thumbnail 200 `image/jpeg`, unsigned read 401, row present
  in `image_assets`.
- Bugs found and fixed during this phase: `ImageRepository` generated a second id so stored rows did not
  match returned image ids; group join decisions could race; chat notifications created one row per
  message; onboarding completion trusted the client flag; `MessagingIT` needed the seeded interest
  catalogue for onboarding; the login E2E helper could fill controlled inputs before hydration (and a
  production build shared `.next` with the dev server, which silently disabled hydration — restarting
  the dev server fixed the served MIME types).

## 5. Not verified / limitations

- Only the P7 spec and `e8-auth-session` were re-run; the remaining Playwright specs were updated for
  the onboarding gate but not re-executed in this pass.
- Group discovery cards keep their generated art; an uploaded banner is shown on the group detail page.
- Chat shows member profile photos from the group detail payload; messages themselves still carry only
  `sender_id`.
- Local filesystem image storage only; no CDN or object-storage integration.
- Owners are the only group admins.
- No browser push notifications.
- Notification cursor pagination uses `created_at` only; identical timestamps could skip a row between
  pages.
- Slow-consumer isolation, multi-host failover and mobile viewport checks remain out of scope.
