@file:Suppress("MatchingDeclarationName") // the rules are the functions; the status is what they return

package com.alirezaiyan.vokab.server.study

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A streak as of today. [coveredDays] are missed days that didn't end it, newest first; they are not
 * counted in [days], so the number stays the days really studied.
 */
data class StreakStatus(
    val days: Int,
    val coveredDays: List<LocalDate>,
    /** Skipping today would lose days of the streak: nothing is left to cover it. */
    val endsTonight: Boolean,
)

/**
 * Consecutive days with a review, ending today or, until today's review, yesterday. With [forgiving],
 * one missed day in any seven is covered.
 */
fun streakStatus(activeDays: Set<LocalDate>, today: LocalDate, forgiving: Boolean): StreakStatus {
    val studiedToday = today in activeDays
    val (days, covered) = walkBack(activeDays, if (studiedToday) today else today.minusDays(1), forgiving)
    val endsTonight = !studiedToday && walkBack(activeDays, today, forgiving).first < days
    return StreakStatus(days, covered, endsTonight)
}

private const val DAYS_BETWEEN_COVERS = 7L

private fun walkBack(activeDays: Set<LocalDate>, from: LocalDate, forgiving: Boolean): Pair<Int, List<LocalDate>> {
    var days = 0
    val covered = mutableListOf<LocalDate>()
    var day = from
    while (true) {
        when {
            day in activeDays -> days++
            // Only a single day between two studied ones; two in a row end the streak.
            forgiving && day.minusDays(1) in activeDays &&
                covered.lastOrNull().let { it == null || ChronoUnit.DAYS.between(day, it) >= DAYS_BETWEEN_COVERS } ->
                covered += day
            else -> return days to covered
        }
        day = day.minusDays(1)
    }
}
