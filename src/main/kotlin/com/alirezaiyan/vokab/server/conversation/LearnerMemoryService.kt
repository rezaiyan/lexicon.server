package com.alirezaiyan.vokab.server.conversation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/** What the voice partner remembers about a learner, per language; the learner can read and erase it. */
@Service
class LearnerMemoryService(
    private val repository: LearnerMemoryRepository,
    private val clock: Clock,
) {

    @Transactional(readOnly = true)
    fun load(userId: Long, language: String): LearnerMemory =
        repository.findByUserIdAndLanguage(userId, language)?.toMemory() ?: LearnerMemory()

    /** Folds a finished session into the memory. Call inside the session-ending transaction. */
    @Transactional
    fun remember(userId: Long, language: String, lessons: SessionLessons) {
        val entity = repository.findByUserIdAndLanguage(userId, language)
        val merged = LearnerMemoryMerge.merge(entity?.toMemory() ?: LearnerMemory(), lessons, LocalDate.now(clock))
        val target = entity ?: LearnerMemoryEntity(
            userId = userId,
            language = language,
            facts = "",
            patterns = "",
            updatedAt = Instant.now(clock),
        )
        save(target, merged)
    }

    @Transactional(readOnly = true)
    fun get(userId: Long, rawLanguage: String): LearnerMemoryDto {
        val language = ConversationInput.languageCode(rawLanguage)
        return load(userId, language).toDto(language)
    }

    /** Removes one fact and/or one mistake pattern (matched ignoring case). */
    @Transactional
    fun forget(userId: Long, request: ForgetMemoryRequest): LearnerMemoryDto {
        val language = ConversationInput.languageCode(request.language)
        val entity = repository.findByUserIdAndLanguage(userId, language) ?: return LearnerMemory().toDto(language)
        val memory = entity.toMemory()
        val fact = request.fact?.trim()?.lowercase()
        val pattern = request.pattern?.trim()?.lowercase()
        val kept = memory.copy(
            facts = memory.facts.filterNot { it.lowercase() == fact },
            patterns = memory.patterns.filterNot { it.pattern.lowercase() == pattern },
            nextFocus = memory.nextFocus?.takeUnless { it.lowercase() == pattern },
        )
        save(entity, kept)
        return kept.toDto(language)
    }

    /** Forgets everything about the learner in one language. */
    @Transactional
    fun clear(userId: Long, rawLanguage: String) {
        val language = ConversationInput.languageCode(rawLanguage)
        repository.findByUserIdAndLanguage(userId, language)?.let(repository::delete)
    }

    private fun save(entity: LearnerMemoryEntity, memory: LearnerMemory) {
        entity.facts = conversationMapper.writeValueAsString(memory.facts)
        entity.patterns = conversationMapper.writeValueAsString(memory.patterns)
        entity.level = memory.level
        entity.nextFocus = memory.nextFocus
        entity.sessions = memory.sessions
        entity.updatedAt = Instant.now(clock)
        repository.save(entity)
    }
}

private fun LearnerMemoryEntity.toMemory() = LearnerMemory(
    facts = conversationMapper.readValue(facts),
    patterns = conversationMapper.readValue(patterns),
    level = level,
    nextFocus = nextFocus,
    sessions = sessions,
)

private fun LearnerMemory.toDto(language: String) = LearnerMemoryDto(
    language = language,
    level = level,
    facts = facts,
    patterns = patterns.map { MistakePatternDto(it.pattern, it.example, it.count) },
    nextFocus = nextFocus,
    sessions = sessions,
)
