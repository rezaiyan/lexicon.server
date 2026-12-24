package com.alirezaiyan.vokab.server.analytics

import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.ApiResponse
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.time.LocalDate

/** Largest page any analytics list returns; out-of-range `limit` values are clamped, not rejected. */
private const val MAX_LIST_LIMIT = 100

private fun clampLimit(limit: Int): Int = limit.coerceIn(1, MAX_LIST_LIMIT)

@RestController
@RequestMapping("/api/v1/analytics")
class AnalyticsController(
    private val analyticsSyncService: AnalyticsSyncService,
    private val studyActivityQueries: StudyActivityQueries,
    private val accuracyQueries: AccuracyQueries,
    private val wordProgressQueries: WordProgressQueries,
    private val weeklyReportService: WeeklyReportService
) {

    @PostMapping("/sync")
    fun syncAnalytics(
        @AuthenticationPrincipal user: AuthUser,
        @Valid @RequestBody request: SyncAnalyticsRequest
    ): ResponseEntity<ApiResponse<SyncAnalyticsResponse>> {
        val response = analyticsSyncService.syncSessions(user.id, request)
        return ResponseEntity.ok(ApiResponse(success = true, data = response))
    }

    @GetMapping("/insights")
    fun getInsights(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<StudyInsightsResponse>> {
        val insights = studyActivityQueries.getStudyInsights(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = insights))
    }

    @GetMapping("/daily-stats")
    fun getDailyStats(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) start: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) end: LocalDate
    ): ResponseEntity<ApiResponse<List<DailyStatsResponse>>> {
        val stats = studyActivityQueries.getDailyStats(user.id, start, end)
        return ResponseEntity.ok(ApiResponse(success = true, data = stats))
    }

    @GetMapping("/difficult-words")
    fun getDifficultWords(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(defaultValue = "3") minReviews: Int,
        @RequestParam(defaultValue = "20") limit: Int
    ): ResponseEntity<ApiResponse<List<DifficultWordResponse>>> {
        val words = wordProgressQueries.getDifficultWords(user.id, minReviews, clampLimit(limit))
        return ResponseEntity.ok(ApiResponse(success = true, data = words))
    }

    @GetMapping("/most-reviewed")
    fun getMostReviewedWords(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(defaultValue = "10") limit: Int
    ): ResponseEntity<ApiResponse<List<MostReviewedWordResponse>>> {
        val words = wordProgressQueries.getMostReviewedWords(user.id, clampLimit(limit))
        return ResponseEntity.ok(ApiResponse(success = true, data = words))
    }

    @GetMapping("/accuracy-by-level")
    fun getAccuracyByLevel(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<AccuracyByLevelResponse>>> {
        val data = accuracyQueries.getAccuracyByLevel(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/accuracy-by-hour")
    fun getAccuracyByHour(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<HourlyAccuracyResponse>>> {
        val data = accuracyQueries.getAccuracyByHour(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/accuracy-by-day-of-week")
    fun getAccuracyByDayOfWeek(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<DayOfWeekAccuracyResponse>>> {
        val data = accuracyQueries.getAccuracyByDayOfWeek(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/sessions")
    fun getRecentSessions(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(defaultValue = "10") limit: Int
    ): ResponseEntity<ApiResponse<List<StudySessionResponse>>> {
        val sessions = studyActivityQueries.getRecentSessions(user.id, clampLimit(limit))
        return ResponseEntity.ok(ApiResponse(success = true, data = sessions))
    }

    @GetMapping("/heatmap")
    fun getHeatmap(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam start: Long,
        @RequestParam end: Long
    ): ResponseEntity<ApiResponse<List<HeatmapDayResponse>>> {
        val data = studyActivityQueries.getHeatmap(user.id, start, end)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/level-transitions")
    fun getLevelTransitions(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<LevelTransitionResponse>>> {
        val data = wordProgressQueries.getLevelTransitions(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/words-mastered")
    fun getWordsMastered(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(defaultValue = "20") limit: Int
    ): ResponseEntity<ApiResponse<List<MasteredWordResponse>>> {
        val data = wordProgressQueries.getWordsMastered(user.id, clampLimit(limit))
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/language-stats")
    fun getLanguageStats(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<LanguagePairStatsResponse>>> {
        val data = accuracyQueries.getStatsByLanguagePair(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/monthly-stats")
    fun getMonthlyStats(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<MonthlyStatsResponse>>> {
        val data = studyActivityQueries.getMonthlyStats(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/response-time-trend")
    fun getResponseTimeTrend(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<ResponseTimeTrendResponse>>> {
        val data = accuracyQueries.getResponseTimeTrend(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/comeback-words")
    fun getComebackWords(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<List<ComebackWordResponse>>> {
        val data = wordProgressQueries.getComebackWords(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }

    @GetMapping("/weekly-report")
    fun getWeeklyReport(
        @AuthenticationPrincipal user: AuthUser,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) day: LocalDate?,
    ): ResponseEntity<ApiResponse<WeeklyReportResponse>> {
        val data = weeklyReportService.getWeeklyReport(user.id, day)
        return ResponseEntity.ok(ApiResponse(success = true, data = data))
    }
}
