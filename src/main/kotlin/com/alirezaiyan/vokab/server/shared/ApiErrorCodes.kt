package com.alirezaiyan.vokab.server.shared

/**
 * Machine-readable `code` values in error responses. Clients branch on these, never on `message`,
 * so the strings are part of the API contract: add new ones freely, never rename.
 */
object ApiErrorCode {
    const val INSUFFICIENT_CREDITS = "INSUFFICIENT_CREDITS"
    const val RATE_LIMITED = "RATE_LIMITED"
    const val UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE"

    /** The learner's AI instructions were refused (422); nothing was charged. */
    const val INSTRUCTIONS_OFF_TOPIC = "INSTRUCTIONS_OFF_TOPIC"
    const val INSTRUCTIONS_UNSAFE = "INSTRUCTIONS_UNSAFE"
    const val INSTRUCTIONS_PERSONAL_DATA = "INSTRUCTIONS_PERSONAL_DATA"

    /** Too many refused instructions; instructions pause for a while (429). */
    const val INSTRUCTIONS_PAUSED = "INSTRUCTIONS_PAUSED"

    /** Instructions could not be screened right now (503); the request works without them. */
    const val INSTRUCTIONS_UNAVAILABLE = "INSTRUCTIONS_UNAVAILABLE"

    /** The voice conversation ended or sat idle too long (410); start a new one. */
    const val CONVERSATION_EXPIRED = "CONVERSATION_EXPIRED"

    /** The conversation's paid turns are used up (409); resend the turn with `extendBlock` to buy more. */
    const val CONVERSATION_BLOCK_USED_UP = "CONVERSATION_BLOCK_USED_UP"
}

/** A voice conversation that ended or idled out. Mapped to 410 with [ApiErrorCode.CONVERSATION_EXPIRED]. */
class ConversationExpiredException : RuntimeException("This conversation has ended")

/** The paid turns ran out. Mapped to 409 with [ApiErrorCode.CONVERSATION_BLOCK_USED_UP]; nothing was charged. */
class ConversationBlockUsedUpException : RuntimeException("This conversation's paid turns are used up")

/**
 * A third-party service we depend on (Apple, OpenRouter, ...) failed or answered unusably.
 * Mapped to 502: the request was fine and may succeed on retry. The message is for logs only.
 */
class UpstreamServiceException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Not enough AI credits for the action. Mapped to 402 Payment Required (not 403: the app
 * treats 401/403 as "session invalid"); the app shows the balance and offers more credits.
 */
class InsufficientCreditsException(action: String, val required: Int, val available: Int) :
    RuntimeException("Not enough credits for $action: needs $required, has $available")

/**
 * The caller exhausted a rate-limit bucket. Mapped to 429, with a `Retry-After` header when
 * [retryAfterSeconds] is known.
 */
class RateLimitExceededException(
    message: String = "Rate limit exceeded. Please try again later.",
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message) {
    companion object {
        /** A rejection that resets in [seconds]; the message rounds up to whole minutes. */
        fun retryIn(seconds: Long): RateLimitExceededException {
            val minutes = maxOf(1, (seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE)
            val unit = if (minutes == 1L) "minute" else "minutes"
            return RateLimitExceededException("Too many requests. Try again in $minutes $unit.", seconds)
        }

        private const val SECONDS_PER_MINUTE = 60L
    }
}
