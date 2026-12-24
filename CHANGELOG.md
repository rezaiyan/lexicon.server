# Changelog

All notable changes to Vokab Server are documented here.

Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions follow [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

### Added
- A day with a finished review earns 1 credit, up to 12 a month (`CREDITS_STUDY_REWARD`, `CREDITS_STUDY_REWARD_LIMIT`)
- Paid AI calls accept an `Idempotency-Key`: sent again after a lost connection, they return the first
  answer (kept for 24 hours) without a new charge
- Share a tag as a link: a snapshot of its words behind an unguessable address, a public page in nine
  languages, and an endpoint the app reads before adding the list
- Invite a friend: both get AI credits after the friend's first review. Off until `INVITE_CREDITS` is set
- Pushes and daily insights in the language the app runs in, reported with the push token
- App links: the well-known files let the apps open shared lists, invites and the tabs
- Weekly numbers for every push type (sent, opened, studied within 24 hours) in the Monday Telegram digest
- `POST /admin/notifications/tokens/audit` checks all active push tokens with a Firebase dry run, and
  switches off those of uninstalled apps with `deactivate=true`

### Changed
- AI prices follow what each call costs: a photo 3 (was 4), a word list 2 (was 3), 20 conversation turns 15 (was 10)
- AI credits are called "ava" in pushes and on the invite page, as in the apps
- One-time benefits are per person: someone who deletes their account and comes back within a year continues
  their credit month and gets no second signup bonus or free conversation. Needs `IDENTITY_HASH_KEY`
- A subscription restored on another account brings the rest of its monthly credits and its reset date
- An invited friend who deletes their account still counts for the inviter
- Word suggestions leave out words the learner has, and are refunded when fewer than half as many come back
- Voice conversations reuse the provider's prompt cache; equal onboarding, translation and example requests
  share one stored answer
- AI calls: one retry when the provider is busy, a pause after repeated failures, answers held to a JSON
  schema, and a daily budget for everything (`AI_DAILY_BUDGET_USD`, 10 by default)
- Voice transcripts are deleted after 90 days (`CONVERSATION_TRANSCRIPT_RETENTION_DAYS`)
- With several servers, only one runs each notification job
- AI calls have a daily limit per user on top of the 5-minute one, and conversations have both
- The server refuses to start when an AI action has no price, or a price or allowance is negative
- Re-engagement pushes no longer blame the learner for being away or promise a milestone
- Learning pushes expire (6 hours, a streak push at the end of the streak day) and replace the previous one
  on the phone instead of piling up
- With nothing true to say, no push goes out: the milestone push and the generic insight are gone, and the
  streak push uses its fixed text in every language

### Fixed
- Credits come back when the server stops in the middle of a paid AI call
- A paid conversation that ends or goes idle before the first turn is refunded
- The voice partner works out what a learner with an accent meant when the phone misheard them, and no longer
  "corrects" words speech recognition got wrong
- A spoken turn may be up to 2000 characters: a long one used to be refused at 500
- Requests sent at the same moment for one conversation are handled one after another, so the first free
  conversation, the paid turns and the recap each count once
- Push tokens of uninstalled apps are switched off when Firebase reports them as unregistered
- Review reminders are logged, so their taps count
- Voice replies are no longer lost when the model's reasoning uses up the token limit
- The AI's notification advice is read even when it comes in a code fence, and a failed answer is asked for
  again the next night instead of being stored as the default for a week
- AI models, limits, credit prices and `COMEBACK_RESCUE_SEND_ENABLED` now reach the container from `.env`
- `STREAK_FORGIVING` and the Android signing keys now reach the container from `.env`

---

## [1.0.2] - 2026-10-23

### Added
- MCP server for AI apps: OAuth 2.1 sign-in, word search with paging, add/tag/delete words,
  due words and progress tools, and a list of connected apps you can disconnect
- AI credits with a free tier and a monthly premium allowance, flat per-feature prices and
  per-user call limits; the daily insight is free for everyone
- Learner instructions and quick picks for photo extraction and vocabulary suggestions, and
  language-aware word identity with v2 photo extraction
- Insights screen (`GET /analytics/insights-screen`) with a coach rule engine, and storage of
  Listening sessions
- Smarter notifications: AI-backed advisor with engagement segments, timezone-aware timing,
  short "bite" due pushes, Word Rush and Listening nudges, open tracking, and comeback rescue
  pushes planned and checked by AI
- Admin notifications dashboard with secure sign-in and manual sends, in-app support chat
  answered from Telegram, runtime config table and email service (SMTP)
- Operations: Docker image published by CI with automatic deploy, health check and rollback,
  nightly database backups, external uptime probe, readiness-backed `/api/v1/health`, JSON
  logs, Prometheus metrics, and an OpenAPI contract checked in CI

### Changed
- Requests, `@Async` and `@Scheduled` jobs run on virtual threads; the production image runs
  on Java 25
- Releases only ship commits whose CI passed on main, reusing the image CI built and scanned

### Security
- Apple ID tokens: verified audience and nonce, and only the token subject is trusted
- Refresh tokens rotate in families; reuse revokes the family, and revoked tokens are rejected
- RevenueCat and Apple webhooks fail closed and verify signatures and audience
- Bounded AI cost and client input, stricter rate limits and client IP handling, scoped word
  upserts, and account deletion purges every user-owned table

### Fixed
- Spring MVC request errors return 4xx instead of 500
- Duplicate notification sends and several PostgreSQL query incompatibilities
- MCP connection-pool deadlock under concurrent calls

---

## [1.0.1] - 2026-03-29

### Added
- Delta sync for words and faster word repository operations
- Word Rush sync and persisted daily insights

---

## [1.0.0] - 2026-03-28

### Added
- Google and Apple Sign-In authentication with JWT token issuance
- Spaced-repetition word management (CRUD, batch delete, tagging)
- Word sync endpoint for offline-first mobile clients
- Streak tracking with daily activity detection
- Leaderboard across all users
- AI vocabulary extraction via OpenRouter (AiController)
- Word Rush mini-game with session sync, analytics, and daily insights
- Push notifications via Firebase Cloud Messaging (FCM)
- RevenueCat webhook integration for subscription management
- Apple App Store server-to-server notifications
- Account deletion with full cascade cleanup (GDPR)
- Flyway-managed schema migrations (V1–V28)
- JaCoCo code coverage reporting with 80% threshold enforcement
- Rate limiting on auth and AI endpoints via Bucket4j
- Health check endpoint (`/actuator/health`)

[Unreleased]: https://github.com/rezaiyan/lexicon.server/compare/v1.0.2...HEAD
[1.0.2]: https://github.com/rezaiyan/lexicon.server/compare/v1.0.1...v1.0.2
[1.0.1]: https://github.com/rezaiyan/lexicon.server/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/rezaiyan/lexicon.server/releases/tag/v1.0.0
