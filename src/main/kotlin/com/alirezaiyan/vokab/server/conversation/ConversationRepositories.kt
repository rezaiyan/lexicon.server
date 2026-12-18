package com.alirezaiyan.vokab.server.conversation

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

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
}

@Repository
interface LearnerMemoryRepository : JpaRepository<LearnerMemoryEntity, Long> {
    fun findByUserIdAndLanguage(userId: Long, language: String): LearnerMemoryEntity?
}
