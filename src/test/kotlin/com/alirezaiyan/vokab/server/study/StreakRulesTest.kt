package com.alirezaiyan.vokab.server.study

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class StreakRulesTest {

    private val today = LocalDate.of(2026, 6, 17)

    /** Days before today with a review: 0 is today. */
    private fun status(vararg daysAgo: Int, forgiving: Boolean = true) =
        streakStatus(daysAgo.map { today.minusDays(it.toLong()) }.toSet(), today, forgiving)

    private fun ago(days: Long) = today.minusDays(days)

    @Test
    fun `one missed day is covered but not counted`() {
        val status = status(0, 1, 3, 4)

        assertEquals(4, status.days)
        assertEquals(listOf(ago(2)), status.coveredDays)
    }

    @Test
    fun `two missed days in a row end the streak`() {
        assertEquals(StreakStatus(2, emptyList(), endsTonight = false), status(0, 1, 4, 5))
    }

    @Test
    fun `a second miss within seven days is not covered`() {
        assertEquals(StreakStatus(5, listOf(ago(1)), endsTonight = false), status(0, 2, 3, 4, 5, 7, 8))
        assertEquals(listOf(ago(1), ago(8)), status(0, 2, 3, 4, 5, 6, 7, 9).coveredDays)
    }

    @Test
    fun `yesterday missed keeps the streak alive until tonight`() {
        val status = status(2, 3, 4)

        assertEquals(3, status.days)
        assertEquals(listOf(ago(1)), status.coveredDays)
        assertTrue(status.endsTonight)
    }

    @Test
    fun `tonight ends nothing when the missed day would be covered`() {
        assertFalse(status(1, 2, 3).endsTonight)
        assertFalse(status(0, 1, 2).endsTonight)
        assertFalse(status(9, 10).endsTonight)
        // Covered three days ago already: skipping today costs the days before that.
        assertTrue(status(1, 2, 4, 5).endsTonight)
    }

    @Test
    fun `without forgiveness every missed day ends it`() {
        assertEquals(StreakStatus(2, emptyList(), endsTonight = false), status(0, 1, 3, forgiving = false))
        assertTrue(status(1, 2, forgiving = false).endsTonight)
        assertEquals(0, status(2, 3, forgiving = false).days)
    }
}
