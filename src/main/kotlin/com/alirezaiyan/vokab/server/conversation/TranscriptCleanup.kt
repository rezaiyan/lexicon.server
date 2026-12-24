package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.shared.AppProperties
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Deletes what learners said, word for word, `app.conversation.transcript-retention-days` after a
 * conversation's last turn. The session with its recap and what the partner remembers stay; those are
 * the learner's to erase.
 */
@Component
class TranscriptCleanup(
    private val turnRepository: ConversationTurnRepository,
    private val appProperties: AppProperties,
    private val clock: Clock,
) {
    @Scheduled(cron = "0 55 0 * * *") // 00:55 UTC nightly
    @Transactional
    fun deleteOldTranscripts() {
        val days = appProperties.conversation.transcriptRetentionDays
        if (days <= 0) return
        val deleted = turnRepository.deleteOfSessionsIdleSince(Instant.now(clock).minus(Duration.ofDays(days)))
        if (deleted > 0) logger.info { "Deleted $deleted conversation turns older than $days days" }
    }
}
