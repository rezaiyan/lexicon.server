package com.alirezaiyan.vokab.server.conversation

import java.time.LocalDate

/**
 * A recurring mistake: a rule, not a sentence ("verb last after weil").
 * [streak] counts sessions in a row where the learner used the rule right and never wrong.
 */
data class MistakePattern(
    val pattern: String,
    val example: String,
    val count: Int,
    val lastWrong: String,
    val streak: Int = 0,
)

/** What the partner knows about the learner before a session starts. */
data class LearnerMemory(
    val facts: List<String> = emptyList(),
    val patterns: List<MistakePattern> = emptyList(),
    /** CEFR level the learner showed last time. */
    val level: String? = null,
    val nextFocus: String? = null,
    val sessions: Int = 0,
)

/** A mistake pattern as the reviewer saw it in one session. */
data class SessionMistake(val pattern: String, val example: String, val times: Int)

/** What one finished session adds to the memory. */
data class SessionLessons(
    val facts: List<String> = emptyList(),
    val wrong: List<SessionMistake> = emptyList(),
    val right: List<String> = emptyList(),
    val level: String? = null,
    val nextFocus: String? = null,
)

/**
 * Folds one session into the memory. A pattern wrong this session gets its count raised and its
 * streak reset; one used right and never wrong gets +1 streak and is dropped (fixed) at [FIXED_STREAK].
 */
internal object LearnerMemoryMerge {
    const val FIXED_STREAK = 3
    const val MAX_PATTERNS = 15
    const val MAX_FACTS = 25

    fun merge(memory: LearnerMemory, lessons: SessionLessons, today: LocalDate): LearnerMemory {
        val byKey = memory.patterns.associateByTo(linkedMapOf()) { it.pattern.key() }
        val wrongKeys = mutableSetOf<String>()
        for (mistake in lessons.wrong) {
            val key = mistake.pattern.key()
            if (key.isEmpty()) continue
            wrongKeys += key
            val times = mistake.times.coerceAtLeast(1)
            byKey[key] = byKey[key]?.copy(
                example = mistake.example.ifBlank { byKey.getValue(key).example },
                count = byKey.getValue(key).count + times,
                lastWrong = today.toString(),
                streak = 0,
            ) ?: MistakePattern(mistake.pattern.trim(), mistake.example.trim(), times, today.toString())
        }
        for (key in lessons.right.map { it.key() }.toSet() - wrongKeys) {
            val known = byKey[key] ?: continue
            val streak = known.streak + 1
            if (streak >= FIXED_STREAK) byKey.remove(key) else byKey[key] = known.copy(streak = streak)
        }
        // The reviewer returns the whole updated list (merged, outdated facts replaced); none keeps the old one.
        // shortcut: a reviewer that drops a known fact forgets it; the learner can still see and edit memory
        val facts = lessons.facts.map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .ifEmpty { memory.facts }
            .take(MAX_FACTS)
        return LearnerMemory(
            facts = facts,
            patterns = byKey.values.sortedByDescending { it.count }.take(MAX_PATTERNS),
            level = lessons.level ?: memory.level,
            nextFocus = lessons.nextFocus?.trim()?.ifEmpty { null } ?: memory.nextFocus,
            sessions = memory.sessions + 1,
        )
    }

    private fun String.key() = trim().lowercase()
}
