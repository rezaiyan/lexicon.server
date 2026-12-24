package com.alirezaiyan.vokab.server.analytics

import com.alirezaiyan.vokab.server.shared.DomainEvent
import com.alirezaiyan.vokab.server.shared.DomainEventPublisher
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** A review round with at least one rated card, played to its end, reached the server. */
data class ReviewRoundFinished(val userId: Long, override val occurredAt: Instant) : DomainEvent

/** Stores study sessions uploaded by the app. */
@Service
class AnalyticsSyncService(
    private val sessionPersister: AnalyticsSessionPersister,
    private val eventPublisher: DomainEventPublisher,
    private val clock: Clock,
) {
    // Not @Transactional at the batch level — each session is saved in its own
    // REQUIRES_NEW transaction via sessionPersister so one bad session in the
    // client's retry queue cannot roll back the entire batch forever.
    fun syncSessions(userId: Long, request: SyncAnalyticsRequest): SyncAnalyticsResponse {
        val syncedIds = mutableListOf<String>()

        for (sessionReq in request.sessions) {
            if (sessionPersister.saveSession(userId, sessionReq)) {
                syncedIds.add(sessionReq.clientSessionId)
            }
        }

        // After the sessions' own transactions: what follows needs a connection of its own
        val saved = request.sessions.filter { it.clientSessionId in syncedIds }
        if (saved.any { it.completedNormally && it.events.isNotEmpty() }) {
            eventPublisher.publish(ReviewRoundFinished(userId, Instant.now(clock)))
        }

        logger.info { "Synced ${syncedIds.size}/${request.sessions.size} sessions for user $userId" }
        return SyncAnalyticsResponse(syncedSessionIds = syncedIds)
    }
}
