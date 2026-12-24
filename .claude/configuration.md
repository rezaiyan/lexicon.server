# Configuration & Environment Variables

## application.yml Summary

All secrets + env-specific values injected via env vars. Without `DATABASE_URL` the app refuses to start; use the `h2` profile for local dev.

## Required in Production

| Env Var | Purpose |
|---|---|
| `DATABASE_URL` | PostgreSQL JDBC URL (e.g., `jdbc:postgresql://host:5432/vokab`) |
| `DATABASE_USERNAME` | DB username |
| `DATABASE_PASSWORD` | DB password |
| `DATABASE_DRIVER` | `org.postgresql.Driver` in prod |
| `JWT_SECRET` | HMAC secret (HS256 mode) OR use RSA keys below |
| `JWT_PRIVATE_KEY` | Base64-encoded RSA private key (RS256 mode) |
| `JWT_PUBLIC_KEY` | Base64-encoded RSA public key (RS256 mode) |
| `OPENROUTER_API_KEY` | API key for OpenRouter AI |
| `REVENUECAT_WEBHOOK_SECRET` | Webhook signature secret |
| `REVENUECAT_API_KEY` | RevenueCat REST API key |
| `FIREBASE_SERVICE_ACCOUNT_PATH` | Path to Firebase service account JSON (or `FIREBASE_CREDENTIALS_JSON` with the JSON itself) |

## Optional / Feature Flags

| Env Var | Default | Description |
|---|---|---|
| `IDENTITY_HASH_KEY` | — | Secret for the hashed benefit claims kept after an account deletion (`BenefitClaims`). Unset = off; never change it |
| `PORT` | `8080` | HTTP server port |
| `JWT_EXPIRATION_MS` | `900000` | Access token TTL (15 min; docker-compose uses 1h for now) |
| `JWT_REFRESH_FAMILY_MAX_AGE_MS` | `15552000000` | Absolute session length (180 days), however often it refreshes |
| `JWT_REFRESH_EXPIRATION_MS` | `7776000000` | Refresh token TTL (90d) |
| `JWT_ISSUER` | `vokab-server` | JWT `iss` claim |
| `JWT_AUDIENCE` | `vokab-client` | JWT `aud` claim |
| `PUSH_NOTIFICATIONS_ENABLED` | `true` | Enable push notifications |
| `VOCABULARY_SUGGESTION_COUNT` | `50` | AI vocabulary suggestions count |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000,...` | CORS whitelist |
| `FLYWAY_ENABLED` | `true` | Run Flyway on startup |
| `REQUEST_LOGGING_ENABLED` | `true` | Log HTTP requests |
| `CI_TEST_AUTH_ENABLED` | `false` | Enable CI-only auth bypass |
| `CI_TEST_SECRET` | — | CI auth secret |
| `CI_TEST_EMAIL` | `ci-maestro@test.vokab.dev` | CI test user email |
| `TEST_EMAILS` | — | Unused (no longer bypasses the `active` check) |
| `OPENROUTER_BASE_URL` | `https://openrouter.ai/api/v1` | OpenRouter base URL |
| `OPENROUTER_FALLBACK_MODEL` | — | Model tried when the main one is down (the voice partner falls back to `OPENROUTER_MODEL`) |
| `AI_DAILY_BUDGET_USD` | `10` | All AI calls stop until midnight UTC at this cost, with an admin alert; `0` = no limit |
| `CONVERSATION_TRANSCRIPT_RETENTION_DAYS` | `90` | Days a voice transcript is kept; recap and memory stay; `0` = forever |
| `AI_RATE_LIMIT_PHOTO_CALLS_PER_DAY` | `150` | Photo extractions per user per day |
| `AI_RATE_LIMIT_AI_CALLS_PER_DAY` | `400` | Text AI calls per user per day |
| `AI_RATE_LIMIT_CONVERSATION_CALLS_PER_DAY` | `700` | Conversation calls (start, turn, end) per user per day |

## AppProperties (Kotlin)

Structured config via `@ConfigurationProperties`:
- `app.jwt.*` → `JwtProperties`
- `app.openrouter.*` → OpenRouter settings
- `app.features.push-notifications-enabled` → reported to the app in `/users/feature-flags` (via `FeatureAccessService`)
- `app.cors.allowed-origins` → CORS
- `app.ci-auth.*` → CI test auth
- `app.security.testEmails` → unused; deactivated users are always rejected

## Local Development

The `h2` profile uses an in-memory DB (`scripts/start-dev.sh` sets it):
```bash
SPRING_PROFILES_ACTIVE=h2 ./gradlew bootRun
```
H2 console at `http://localhost:8080/h2-console` (JDBC URL: `jdbc:h2:mem:vokabdb`).

Tests (`./gradlew test`) run on PostgreSQL 17 via Testcontainers with the real Flyway migrations, so Docker must be running.

Scripts:
- `scripts/start-dev.sh` — local dev
- `scripts/test-endpoints.sh` — smoke test API
