package com.alirezaiyan.vokab.server.conversation

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.data.domain.Limit
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Ends paid conversations that went idle before the first turn, which gives their credits back: the
 * app was closed or lost its connection while the conversation started, so nobody ever used it.
 */
@Component
class UnusedConversationRefunds(
    private val sessionRepository: ConversationSessionRepository,
    private val conversationService: ConversationService,
    private val clock: Clock,
) {
    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT2M")
    fun refundUnused() {
        val idleSince = Instant.now(clock).minus(ConversationService.IDLE_TIMEOUT)
        sessionRepository.findPaidButUnused(ConversationStatus.ACTIVE, idleSince, Limit.of(BATCH)).forEach { session ->
            runCatching { conversationService.end(session.userId, requireNotNull(session.id)) }
                .onSuccess { logger.info { "Refunded unused conversation ${session.id}" } }
                .onFailure { logger.error(it) { "Refund of unused conversation ${session.id} failed" } }
        }
    }

    private companion object {
        const val BATCH = 200
    }
}
