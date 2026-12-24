package com.alirezaiyan.vokab.server.analytics.insightsscreen

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

const val MASTERED_LEVEL = 6

data class ReviewFact(
    val wordId: Long,
    val wordText: String,
    val correct: Boolean,
    val previousLevel: Int,
    val newLevel: Int,
    val reviewedAt: Long,
    /** [reviewedAt] in the snapshot zone, precomputed once at load time. */
    val localDate: LocalDate,
    val localHour: Int,
)

data class WordRef(val id: Long, val text: String)

data class WordAccuracy(val id: Long, val text: String, val accuracyPct: Int, val reviews: Int)

data class WordRushSummary(val gamesPlayed: Long, val bestScore: Int, val recentScores: List<Int>)

/** Everything the insights screen needs, loaded once per request. Times are interpreted in [zone]. */
data class LearnerSnapshot(
    val zone: ZoneId,
    val now: ZonedDateTime,
    /** Review facts from the last [HISTORY_DAYS] local days, oldest first. */
    val reviews: List<ReviewFact>,
    val totalReviewsAllTime: Long,
    val wordsPerLevel: Map<Int, Long>,
    val masteredTotal: Long,
    val currentStreak: Int,
    val remindersEnabled: Boolean,
    val difficultWords: List<WordAccuracy>,
    val comebackWords: List<WordRef>,
    val wordRush: WordRushSummary?,
    /** Language the copy (headline, coach cards) is written in. */
    val locale: Locale = Locale.ENGLISH,
) {
    val today: LocalDate get() = now.toLocalDate()
    val weekStart: LocalDate get() = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    companion object {
        /** 12 weeks: the heatmap window and the history every rule reads from. */
        const val HISTORY_DAYS = 84L
    }
}
