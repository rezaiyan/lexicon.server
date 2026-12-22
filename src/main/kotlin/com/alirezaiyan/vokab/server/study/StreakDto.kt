package com.alirezaiyan.vokab.server.study

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import java.time.LocalDate

/** Most reviews one activity record may add (matches the 1000-word sync batch). */
const val MAX_REVIEWS_PER_RECORD = 1000

data class StreakResponse(
    /** Days studied in a row; alive until the end of today even before today's review. */
    val currentStreak: Int,
    /** Missed days the streak survived, newest first (ISO dates). */
    val coveredDays: List<LocalDate> = emptyList(),
)

data class RecordActivityRequest(
    /** Words reviewed since the last record. */
    @field:Min(0)
    @field:Max(MAX_REVIEWS_PER_RECORD.toLong())
    val count: Int = 1
)
