package com.alirezaiyan.vokab.server.conversation

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
interface ConversationSessionRepository : JpaRepository<ConversationSession, Long> {
    fun findByUserIdAndClientSessionId(userId: Long, clientSessionId: String): ConversationSession?

    fun findByIdAndUserId(id: Long, userId: Long): ConversationSession?

    fun existsByUserId(userId: Long): Boolean

    fun findFirstByUserIdAndStatusOrderByLastTurnAtDesc(userId: Long, status: ConversationStatus): ConversationSession?

    /**
     * Conversations the learner talked in and never ended: past continuing ([expired]), or idle since [idle]
     * with a newer one started meanwhile. None from before [oldest].
     */
    @Query(
        "SELECT s FROM ConversationSession s WHERE s.status = :status AND s.turnsUsed > 0 " +
            "AND s.lastTurnAt >= :oldest AND (s.lastTurnAt < :expired OR (s.lastTurnAt < :idle AND EXISTS " +
            "(SELECT n.id FROM ConversationSession n WHERE n.userId = s.userId AND n.id > s.id))) " +
            "ORDER BY s.lastTurnAt"
    )
    @Suppress("LongParameterList") // one per bound of the query
    fun findAbandoned(
        status: ConversationStatus,
        oldest: Instant,
        expired: Instant,
        idle: Instant,
        limit: Limit,
    ): List<ConversationSession>

    /** Paid conversations nobody said anything in, untouched since [before]. */
    @Query(
        "SELECT s FROM ConversationSession s WHERE s.status = :status AND s.turnsUsed = 0 " +
            "AND s.startSpendId IS NOT NULL AND s.lastTurnAt < :before ORDER BY s.lastTurnAt"
    )
    fun findPaidButUnused(status: ConversationStatus, before: Instant, limit: Limit): List<ConversationSession>

    /** Row lock for the short write that counts a turn. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM ConversationSession s WHERE s.id = :id")
    fun findForUpdate(id: Long): ConversationSession?

    /** 1 when the lease was free (or had run out) and is now the caller's, else 0. */
    @Modifying
    @Query(
        "UPDATE ConversationSession s SET s.busyUntil = :until " +
            "WHERE s.id = :id AND (s.busyUntil IS NULL OR s.busyUntil < :now)"
    )
    fun acquireLease(id: Long, now: Instant, until: Instant): Int

    /** Frees the lease that ends at [until]; 0 when it ran out and someone else holds a newer one. */
    @Modifying
    @Query("UPDATE ConversationSession s SET s.busyUntil = NULL WHERE s.id = :id AND s.busyUntil = :until")
    fun releaseLease(id: Long, until: Instant): Int
}

@Repository
interface ConversationStartLeaseRepository : JpaRepository<ConversationStartLease, Long> {

    /** No conflict target, so it also runs on H2; the primary key is the only unique constraint. */
    @Modifying
    @Query(
        value = "INSERT INTO conversation_start_leases (user_id) VALUES (:userId) ON CONFLICT DO NOTHING",
        nativeQuery = true,
    )
    fun insertIfAbsent(userId: Long): Int

    /** As [ConversationSessionRepository.acquireLease]. */
    @Modifying
    @Query(
        "UPDATE ConversationStartLease l SET l.busyUntil = :until " +
            "WHERE l.userId = :userId AND (l.busyUntil IS NULL OR l.busyUntil < :now)"
    )
    fun acquire(userId: Long, now: Instant, until: Instant): Int

    @Modifying
    @Query("UPDATE ConversationStartLease l SET l.busyUntil = NULL WHERE l.userId = :userId AND l.busyUntil = :until")
    fun release(userId: Long, until: Instant): Int
}

@Repository
interface ConversationTurnRepository : JpaRepository<ConversationTurn, Long> {
    fun findBySessionIdAndClientTurnId(sessionId: Long, clientTurnId: String): ConversationTurn?

    fun findAllBySessionIdOrderBySeq(sessionId: Long): List<ConversationTurn>

    @Modifying
    @Query(
        "DELETE FROM ConversationTurn t WHERE t.sessionId IN " +
            "(SELECT s.id FROM ConversationSession s WHERE s.lastTurnAt < :before)",
    )
    fun deleteOfSessionsIdleSince(before: Instant): Int
}

@Repository
interface LearnerMemoryRepository : JpaRepository<LearnerMemoryEntity, Long> {
    fun findByUserIdAndLanguage(userId: Long, language: String): LearnerMemoryEntity?
}
