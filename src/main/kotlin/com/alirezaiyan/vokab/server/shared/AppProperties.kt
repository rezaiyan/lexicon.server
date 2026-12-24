package com.alirezaiyan.vokab.server.shared

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.math.BigDecimal
import java.time.Duration

@Configuration
@ConfigurationProperties(prefix = "app")
data class AppProperties(
    var jwt: JwtConfig = JwtConfig(),
    var firebase: FirebaseAppConfig = FirebaseAppConfig(),
    var openrouter: OpenRouterConfig = OpenRouterConfig(),
    var apple: AppleConfig = AppleConfig(),
    var revenuecat: RevenueCatConfig = RevenueCatConfig(),
    var cors: CorsConfig = CorsConfig(),
    var features: FeatureFlagsConfig = FeatureFlagsConfig(),
    var security: SecurityConfig = SecurityConfig(),
    var logging: LoggingConfig = LoggingConfig(),
    var vocabulary: VocabularyConfig = VocabularyConfig(),
    var ciAuth: CiAuthConfig = CiAuthConfig(),
    var notifications: NotificationsConfig = NotificationsConfig(),
    var geolocation: GeoLocationConfig = GeoLocationConfig(),
    var rateLimit: RateLimitProperties = RateLimitProperties(),
    var aiInstructions: AiInstructionsConfig = AiInstructionsConfig(),
    var mcp: McpConfig = McpConfig(),
    var passkey: PasskeyConfig = PasskeyConfig(),
    var streak: StreakConfig = StreakConfig(),
    var links: LinksConfig = LinksConfig(),
    var conversation: ConversationConfig = ConversationConfig(),
    /** Secret for hashing sign-in identities after an account deletion (see `BenefitClaims`). Blank = off. */
    var identityHashKey: String = "",
)

/** Links shared from the app. [baseUrl] is the web app's address; Caddy routes the public pages here. */
data class LinksConfig(var baseUrl: String = "https://hamava.alirezaiyan.com")

data class StreakConfig(
    /** One missed day in seven doesn't end a streak. Off = every missed day does. */
    var forgiving: Boolean = true,
)

/** Passkey (WebAuthn) relying party. Changing [rpId] orphans every passkey already created. */
data class PasskeyConfig(
    /**
     * The domain passkeys belong to. Its well-known files ([com.alirezaiyan.vokab.server.auth.PasskeyWellKnownController],
     * routed there by Caddy) list the apps allowed to use them.
     */
    var rpId: String = "lexicon.alirezaiyan.com",
    /** Shown by some credential providers next to the account. */
    var rpName: String = "Hamava",
    /** Android app allowed to use the passkeys. */
    var androidPackage: String = "com.alirezaiyan.vokab",
    /** SHA-256 of each Android signing certificate, `AA:BB:…` as keytool and Play Console print it (comma-separated). */
    var androidCertFingerprints: String = "",
    /** iOS apps allowed to use the passkeys, `<Team ID>.<bundle ID>` (comma-separated). */
    var iosAppIds: String = "VFCFJC7Y5J.com.alirezaiyan.vokab",
    /** Origins accepted besides `https://<rpId>` and the Android signing keys (comma-separated). */
    var origins: String = "",
    /** How long a sign-up or sign-in challenge stays valid. */
    var challengeTtlSeconds: Long = 300,
) {
    val androidFingerprintList: List<String> get() = commaSeparated(androidCertFingerprints)
    val iosAppIdList: List<String> get() = commaSeparated(iosAppIds)

    /** `https://<rpId>` for iOS and the web, one `android:apk-key-hash:` per Android signing key, then [origins]. */
    val originSet: Set<String>
        get() = setOf("https://$rpId") + androidFingerprintList.map(::androidOrigin) + commaSeparated(origins)
}

private fun commaSeparated(value: String): List<String> = value.split(",").map { it.trim() }.filter { it.isNotEmpty() }

private const val SHA256_BYTES = 32

/** The origin Android puts in a passkey response: base64url (no padding) of the signing certificate's SHA-256. */
private fun androidOrigin(sha256Fingerprint: String): String {
    val bytes = sha256Fingerprint.split(":").map { it.toInt(radix = 16).toByte() }.toByteArray()
    require(bytes.size == SHA256_BYTES) { "Not a SHA-256 fingerprint: $sha256Fingerprint" }
    return "android:apk-key-hash:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** OAuth for MCP clients; only read while `spring.ai.mcp.server.enabled` is true. */
data class McpConfig(
    /** Public origin clients reach us at; the issuer of MCP tokens and base of every OAuth URL. */
    var issuer: String = "http://localhost:8080",
    /** Older public origins that keep working, each under its own name, for apps connected there. */
    var previousIssuers: List<String> = emptyList(),
    /** RSA JWK (with private part) signing MCP tokens; created on first start. Never the app's JWT key. */
    var signingKeyPath: String = "./keys/mcp-signing-key.json",
    /** Short-lived access tokens; every client also gets a rotating refresh token. */
    var accessTokenMinutes: Long = 60,
    var refreshTokenDays: Long = 30,
    /**
     * Browser origins allowed to call `/mcp` besides our own (DNS-rebinding guard). Requests
     * without an Origin header (native and server-side clients) are unaffected.
     */
    var allowedOrigins: List<String> = emptyList(),
    /** Firebase web config for the sign-in page (the same public values the web app ships). */
    var firebaseWebApiKey: String = "",
    var firebaseAuthDomain: String = "",
    var firebaseProjectId: String = "",
)

data class JwtConfig(
    var expirationMs: Long = 900_000, // 15 minutes
    var refreshExpirationMs: Long = 7_776_000_000, // 90 days
    var refreshTokenGracePeriodMs: Long = 30_000, // 30 seconds grace period for rotated tokens
    var refreshFamilyMaxAgeMs: Long = 15_552_000_000, // 180 days: a session ends then, however often it refreshes
    var privateKeyPath: String = "",
    var publicKeyPath: String = "",
    var privateKey: String = "", // Base64-encoded RSA private key (for ephemeral deployments)
    var publicKey: String = "",  // Base64-encoded RSA public key (for ephemeral deployments)
    var issuer: String = "vokab-server",
    var audience: String = "vokab-client"
)

data class FirebaseAppConfig(
    var serviceAccountPath: String = ""
)

data class OpenRouterConfig(
    var apiKey: String = "",
    var baseUrl: String = "https://openrouter.ai/api/v1",
    var model: String = "anthropic/claude-haiku-4.5",
    /** Model for second-opinion checks (the rescue copy judge); blank = [model]. */
    var judgeModel: String = "",
    /** Model for the voice partner's replies and recap; blank = [model]. */
    var conversationModel: String = "",
    /** OpenRouter reasoning effort for the voice partner (none, minimal, low...); blank = model default. */
    var conversationReasoning: String = "",
    var timeoutSeconds: Long = 60,
    /**
     * `max_tokens` for calls whose answer is a few sentences or a small JSON object. Long answers
     * (photo extraction, vocabulary lists, rescue copy) have their own, larger cap in `AiOperation`.
     */
    var maxTokens: Int = 1024,
    /** Model to try when the main one is down or rate-limited; blank = none. The voice partner falls back to [model]. */
    var fallbackModel: String = "",
    /** Most all AI calls together may cost per UTC day; past it they fail until midnight. 0 = no limit. */
    var dailyBudgetUsd: BigDecimal = BigDecimal.TEN,
)

/**
 * Longer than one answer from the model can take: a call and its busy retry, then both again when it was
 * cut off (OpenRouterClient), plus a margin. Work still marked as running after this died with its server.
 */
fun OpenRouterConfig.longestAiWork(): Duration =
    Duration.ofSeconds(timeoutSeconds * MAX_CALLS_PER_ANSWER).plus(AI_WORK_MARGIN)

private const val MAX_CALLS_PER_ANSWER = 4L
private val AI_WORK_MARGIN: Duration = Duration.ofSeconds(30)

data class ConversationConfig(
    /** Days a voice conversation's transcript is kept after its last turn. 0 = forever. */
    var transcriptRetentionDays: Long = 90,
)

data class AppleConfig(
    /** Bundle / Services IDs accepted as the `aud` of Apple ID tokens (comma-separated). */
    var clientIds: String = "com.alirezaiyan.vokab",
    /** Apple Developer team id: issuer of the client secret Apple's token endpoints require. */
    var teamId: String = "",
    /** Id of the Sign in with Apple key (.p8) that signs the client secret. */
    var keyId: String = "",
    /** That key's PKCS#8 PEM. Without team, key id and key, Apple tokens are never stored or revoked. */
    var privateKey: String = "",
) {
    val clientIdSet: Set<String>
        get() = clientIds.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    val canCallTokenApi: Boolean
        get() = teamId.isNotBlank() && keyId.isNotBlank() && privateKey.isNotBlank()
}

data class RevenueCatConfig(
    /** Static `Authorization` header value configured on the RevenueCat webhook. Required. */
    var webhookSecret: String = "",
    /** HMAC signing secret; when set, every delivery must carry a valid `X-RevenueCat-Webhook-Signature`. */
    var webhookSigningSecret: String = "",
    /** Max age/skew of the signature timestamp (`t=`), in seconds. */
    var webhookSignatureToleranceSeconds: Long = 300,
    var apiKey: String = ""
)

data class CorsConfig(
    var allowedOrigins: String = "http://localhost:3000"
)

data class FeatureFlagsConfig(
    var pushNotificationsEnabled: Boolean = true
)

data class SecurityConfig(
    var testEmails: String = "",  // Unused: deactivated users are always rejected
    var adminApiKey: String = ""  // Static key for X-Admin-Key header (CLI access to /admin/**)
)

data class LoggingConfig(
    var enabled: Boolean = true,
    // The Docker healthcheck hits /api/v1/health every 30s
    var excludePatterns: String = "/api/v1/health,/actuator/**,/h2-console/**",
)

/**
 * Vocabulary-related configuration.
 *
 * The suggestionCount value controls how many vocabulary items the AI
 * should generate for onboarding and suggest-vocabulary flows.
 * It can be overridden via environment variable:
 *
 *   APP_VOCABULARY_SUGGESTIONCOUNT=150
 */
data class VocabularyConfig(
    var suggestionCount: Int = 50
)

/**
 * Per-user call limits for the paid AI endpoints. Each limit resets in full every [windowMinutes].
 * Photo extraction has its own, smaller limit because each call costs more. The daily limits sit far
 * above what a month's credits buy in real use; they bound calls that end up refunded, which credits don't.
 */
data class RateLimitProperties(
    var windowMinutes: Long = 5,
    var photoCalls: Long = 20,
    var aiCalls: Long = 50,
    /** Starting, talking in and ending voice conversations. */
    var conversationCalls: Long = 60,
    var photoCallsPerDay: Long = 150,
    var aiCallsPerDay: Long = 400,
    var conversationCallsPerDay: Long = 700,
    /** Sign-in attempts (Google, Apple, CI token) per IP per minute. */
    var authPerMinute: Long = 20,
    /** Token refreshes per IP per minute. */
    var refreshPerMinute: Long = 60,
    /** Unauthenticated onboarding AI calls across all IPs: a ceiling on that bill, not a per-user limit. */
    var onboardingGlobalPerHour: Long = 200,
    var onboardingGlobalPerDay: Long = 2000,
    /** Failed admin key attempts across all IPs per hour before admin key auth pauses for everyone. */
    var adminFailuresGlobalPerHour: Long = 50,
)

/** The learner-instruction guard (see `InstructionGuard`). */
data class AiInstructionsConfig(
    /** Refused instructions a user may have per [rejectionWindowMinutes] before instructions pause. */
    var maxRejections: Long = 5,
    var rejectionWindowMinutes: Long = 60,
    /** How long the guard waits for the judge before refusing as unavailable (fails closed). */
    var judgeTimeoutSeconds: Long = 8,
)

data class CiAuthConfig(
    var enabled: Boolean = false,
    var secret: String = "",
    var testEmail: String = "ci-maestro@test.vokab.dev",
    /** Account for marketing screenshots and recordings, kept apart from the CI user's test data. */
    var showcaseEmail: String = "showcase@test.vokab.dev",
)

data class NotificationsConfig(
    var admin: AdminConfig = AdminConfig()
) {
    data class AdminConfig(
        var enabled: Boolean = true,
        var telegram: TelegramConfig = TelegramConfig()
    )
}

/**
 * The admin bot and its forum chat (Ops HQ). Bots, chats and topic ids are registered in
 * ~/projects/telegram-hub/registry.json; this bot owns the webhook, so nothing else may poll it.
 */
data class TelegramConfig(
    var botToken: String = "",
    var chatId: String = "",
    /** Telegram echoes it in `X-Telegram-Bot-Api-Secret-Token`; blank rejects every webhook call. */
    var webhookSecret: String = "",
    var topics: TelegramTopics = TelegramTopics(),
)

/** Message thread id of each admin topic; 0 posts to the chat's General topic (or a plain chat). */
data class TelegramTopics(
    var users: Long = 0,
    var alerts: Long = 0,
    var digests: Long = 0,
    var support: Long = 0,
) {
    fun threadOf(topic: AdminTopic): Long? = when (topic) {
        AdminTopic.USERS -> users
        AdminTopic.ALERTS -> alerts
        AdminTopic.DIGESTS -> digests
        AdminTopic.SUPPORT -> support
    }.takeIf { it > 0 }
}

/** Where an admin message belongs in the Ops HQ chat. */
enum class AdminTopic {
    /** Sign-ups, sign-ins. */
    USERS,
    /** Needs attention now. */
    ALERTS,
    /** Scheduled summaries. */
    DIGESTS,
    /** Support chat; replies there come back through the webhook. */
    SUPPORT,
}

data class GeoLocationConfig(
    var databasePath: String = ""
)
