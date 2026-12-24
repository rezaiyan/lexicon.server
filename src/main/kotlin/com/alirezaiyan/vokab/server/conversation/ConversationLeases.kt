package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.RateLimitExceededException
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

private val logger = KotlinLogging.logger {}

/**
 * Lets one request at a time work on a conversation, or start one for a learner. A model call takes
 * seconds, so this is a lease in a row rather than a row lock: no transaction or connection is held
 * while the model answers. A request that finds the lease taken waits for it (a learner who presses
 * "I'm done" while the partner is still answering must not lose the recap), then sees what the
 * first one left behind.
 *
 * Work must re-read its state inside the lease.
 */
@Component
class ConversationLeases(
    private val sessionRepository: ConversationSessionRepository,
    private val startLeaseRepository: ConversationStartLeaseRepository,
    private val appProperties: AppProperties,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val tx = TransactionTemplate(transactionManager)

    fun <T> forStart(userId: Long, work: () -> T): T {
        inTx { startLeaseRepository.insertIfAbsent(userId) }
        return hold(
            acquire = { now, until -> startLeaseRepository.acquire(userId, now, until) },
            release = { until -> startLeaseRepository.release(userId, until) },
            work = work,
        )
    }

    fun <T> forSession(sessionId: Long, work: () -> T): T = hold(
        acquire = { now, until -> sessionRepository.acquireLease(sessionId, now, until) },
        release = { until -> sessionRepository.releaseLease(sessionId, until) },
        work = work,
    )

    /** [acquire] and [release] return the rows they changed; the lease's own end time identifies it. */
    private fun <T> hold(acquire: (Instant, Instant) -> Int, release: (Instant) -> Int, work: () -> T): T {
        val lease = await(acquire)
        try {
            return work()
        } finally {
            // Must not mask the work's own outcome; an unreleased lease runs out by itself
            runCatching { inTx { release(lease) } }.onFailure { logger.warn(it) { "Lease release failed" } }
        }
    }

    private fun await(acquire: (Instant, Instant) -> Int): Instant {
        val giveUpAt = System.nanoTime() + MAX_WAIT.toNanos()
        while (true) {
            // Whole microseconds, as the database stores them, so release finds the same value
            val now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
            val until = now.plus(leaseLength())
            if (inTx { acquire(now, until) } == 1) return until
            if (System.nanoTime() >= giveUpAt) {
                // 429, not 409: the app reads every 409 on a turn as "the paid turns are used up"
                throw RateLimitExceededException("Still working on your last message.", RETRY_AFTER_SECONDS)
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    /** Longer than the slowest work: a turn asks at most twice, and each answer can take several calls. */
    private fun leaseLength(): Duration =
        Duration.ofSeconds(appProperties.openrouter.timeoutSeconds * MAX_MODEL_CALLS).plus(LEASE_MARGIN)

    private fun inTx(block: () -> Int): Int = tx.execute { block() }

    private companion object {
        /** One answer: a call and its busy retry, then both again when it was cut off (OpenRouterClient). */
        const val MAX_MODEL_CALLS = 4L
        const val POLL_MILLIS = 200L
        const val RETRY_AFTER_SECONDS = 5L
        val LEASE_MARGIN: Duration = Duration.ofSeconds(30)
        val MAX_WAIT: Duration = Duration.ofSeconds(30)
    }
}
