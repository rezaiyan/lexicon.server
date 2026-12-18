package com.alirezaiyan.vokab.server.conversation

import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LearnerMemoryMergeTest {

    private val today = LocalDate.of(2026, 12, 17)
    private val weil = MistakePattern("Verb last after weil", "weil ich muss -> weil ich muss arbeiten", 4, "2026-12-16", 2)

    @Test
    fun `a repeated mistake joins its pattern and resets the streak`() {
        val merged = LearnerMemoryMerge.merge(
            LearnerMemory(patterns = listOf(weil)),
            SessionLessons(wrong = listOf(SessionMistake("verb last after WEIL ", "weil ich habe Zeit", 2))),
            today,
        )

        val pattern = merged.patterns.single()
        assertEquals(6, pattern.count)
        assertEquals(0, pattern.streak)
        assertEquals("2026-12-17", pattern.lastWrong)
        assertEquals("weil ich habe Zeit", pattern.example)
    }

    @Test
    fun `using a pattern right raises the streak and the third time retires it`() {
        val once = LearnerMemoryMerge.merge(
            LearnerMemory(patterns = listOf(weil.copy(streak = 1))),
            SessionLessons(right = listOf("Verb last after weil")),
            today,
        )
        assertEquals(2, once.patterns.single().streak)

        val fixed = LearnerMemoryMerge.merge(once, SessionLessons(right = listOf("Verb last after weil")), today)
        assertEquals(emptyList(), fixed.patterns)
    }

    @Test
    fun `right and wrong in the same session counts as wrong`() {
        val merged = LearnerMemoryMerge.merge(
            LearnerMemory(patterns = listOf(weil)),
            SessionLessons(
                wrong = listOf(SessionMistake("Verb last after weil", "", 1)),
                right = listOf("Verb last after weil"),
            ),
            today,
        )

        assertEquals(0, merged.patterns.single().streak)
        assertEquals(weil.example, merged.patterns.single().example)
    }

    @Test
    fun `the reviewer's updated fact list replaces the old one and an empty one keeps it`() {
        val old = LearnerMemory(facts = listOf("Works on an app since two weeks", "Has a cat"))
        val updated = LearnerMemoryMerge.merge(
            old,
            SessionLessons(facts = listOf("Works on a React Native app", "Has a cat")),
            today,
        )
        val kept = LearnerMemoryMerge.merge(old, SessionLessons(), today)

        assertEquals(listOf("Works on a React Native app", "Has a cat"), updated.facts)
        assertEquals(old.facts, kept.facts)
    }

    @Test
    fun `facts are deduplicated and patterns sorted by count`() {
        val merged = LearnerMemoryMerge.merge(
            LearnerMemory(facts = listOf("Has a dog"), patterns = listOf(weil), sessions = 3),
            SessionLessons(
                facts = listOf("has a dog", "Cycles on Zwift"),
                wrong = listOf(SessionMistake("Verb second", "Heute ich -> Heute habe ich", 9)),
            ),
            today,
        )

        assertEquals(listOf("has a dog", "Cycles on Zwift"), merged.facts)
        assertEquals(listOf("Verb second", "Verb last after weil"), merged.patterns.map { it.pattern })
        assertEquals(4, merged.sessions)
        assertNull(merged.nextFocus)
    }
}
