package com.alirezaiyan.vokab.server.conversation

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.data.domain.Limit
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** Closes conversations that were left open: the app was killed, or lost its connection. */
@Component
class IdleConversations(
    private val sessionRepository: ConversationSessionRepository,
    private val conversationService: ConversationService,
    private val clock: Clock,
) {
    /** Gives the credits back when nobody ever said anything. */
    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT2M")
    fun refundUnused() {
        val idleSince = Instant.now(clock).minus(IDLE)
        close(sessionRepository.findPaidButUnused(ConversationStatus.ACTIVE, idleSince, Limit.of(BATCH)))
    }

    /** Reviews the ones that were used, or the partner would never remember what was said in them. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    fun reviewAbandoned() {
        val now = Instant.now(clock)
        val expired = now.minus(ConversationService.RESUME_WINDOW)
        close(
            sessionRepository.findAbandoned(
                status = ConversationStatus.ACTIVE,
                // Much older lessons would overwrite what the partner learned since
                oldest = expired.minus(LATE_BY),
                expired = expired,
                idle = now.minus(IDLE),
                limit = Limit.of(BATCH),
            ),
        )
    }

    private fun close(sessions: List<ConversationSession>) = sessions.forEach { session ->
        runCatching { conversationService.end(session.userId, requireNotNull(session.id), giveUp = true) }
            .onSuccess { logger.info { "Closed idle conversation ${session.id}" } }
            .onFailure { logger.error(it) { "Closing idle conversation ${session.id} failed" } }
    }

    companion object {
        /** Long enough for a learner who was called away before their first word. */
        val IDLE: Duration = Duration.ofHours(2)

        /** Time the hourly job has to pick up an expired conversation, server downtime included. */
        private val LATE_BY: Duration = Duration.ofDays(1)
        private const val BATCH = 200
    }
}
