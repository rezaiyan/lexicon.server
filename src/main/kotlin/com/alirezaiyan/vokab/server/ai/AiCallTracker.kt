package com.alirezaiyan.vokab.server.ai

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Outcome of the most recent OpenRouter calls, so health can report the provider without making
 * its own (paid, slow) API calls on every probe, and so callers stop waiting on a provider that is
 * down ([circuitOpen]).
 */
@Component
class AiCallTracker(private val clock: Clock) {

    @Volatile private var successAt: Instant? = null
    @Volatile private var failureAt: Instant? = null

    private val failuresInARow = AtomicInteger()

    val lastSuccessAt: Instant? get() = successAt
    val lastFailureAt: Instant? get() = failureAt

    fun record(success: Boolean) {
        if (success) {
            successAt = Instant.now(clock)
            failuresInARow.set(0)
        } else {
            failureAt = Instant.now(clock)
            failuresInARow.incrementAndGet()
        }
    }

    /**
     * True for [OPEN_FOR] after [MAX_FAILURES] failures in a row: calls should fail at once. After
     * that calls go through again, and the first one that fails starts another pause.
     */
    val circuitOpen: Boolean
        get() = failuresInARow.get() >= MAX_FAILURES &&
            failureAt?.plus(OPEN_FOR)?.isAfter(Instant.now(clock)) == true

    /** The latest call failed and nothing has succeeded since. */
    val failing: Boolean
        get() {
            val failure = lastFailureAt ?: return false
            val success = lastSuccessAt ?: return true
            return failure.isAfter(success)
        }

    companion object {
        const val MAX_FAILURES = 5
        val OPEN_FOR: Duration = Duration.ofSeconds(30)
    }
}
