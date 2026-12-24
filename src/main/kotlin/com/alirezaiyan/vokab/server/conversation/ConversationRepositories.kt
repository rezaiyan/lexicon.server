package com.alirezaiyan.vokab.server.conversation

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
interface ConversationSessionRepository : JpaRepository<ConversationSession, Long> {
    fun findByUserIdAndClientSessionId(userId: Long, clientSessionId: String): ConversationSession?

    fun findByIdAndUserId(id: Long, userId: Long): ConversationSession?

    fun existsByUserId(userId: Long): Boolean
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
