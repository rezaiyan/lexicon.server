package com.alirezaiyan.vokab.server.analytics.insightsscreen.rules

import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionKind
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachCardDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachRule
import com.alirezaiyan.vokab.server.analytics.insightsscreen.LearnerSnapshot
import com.alirezaiyan.vokab.server.analytics.insightsscreen.card
import com.alirezaiyan.vokab.server.analytics.insightsscreen.countText
import com.alirezaiyan.vokab.server.analytics.insightsscreen.gatedAccuracyPct
import com.alirezaiyan.vokab.server.analytics.insightsscreen.bestHour
import com.alirezaiyan.vokab.server.analytics.insightsscreen.reviewsByDate
import com.alirezaiyan.vokab.server.analytics.insightsscreen.text
import org.springframework.stereotype.Component

@Component
class StreakAtRiskRule : CoachRule {
    override val type = "STREAK_AT_RISK"
    override val priority = 100

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        if (snapshot.currentStreak < 1 || snapshot.now.hour < EVENING_HOUR) return null
        val byDate = snapshot.reviewsByDate()
        val studiedToday = (byDate[snapshot.today] ?: 0) > 0
        val studiedYesterday = (byDate[snapshot.today.minusDays(1)] ?: 0) > 0
        if (studiedToday || !studiedYesterday) return null
        return card(
            snapshot,
            title = snapshot.countText("coach.streakAtRisk.title", snapshot.currentStreak),
            body = snapshot.text("coach.streakAtRisk.body"),
            action = CoachActionDto(CoachActionKind.START_REVIEW, label = snapshot.text("action.reviewNow")),
        )
    }

    companion object {
        const val EVENING_HOUR = 18
    }
}

@Component
class BestTimeRule : CoachRule {
    override val type = "BEST_TIME"
    override val priority = 60

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        if (snapshot.remindersEnabled) return null
        val overall = snapshot.reviews.gatedAccuracyPct() ?: return null
        val (hour, accuracy) = snapshot.bestHour()
            ?.takeIf { (_, accuracy) -> accuracy - overall >= MIN_LIFT_POINTS }
            ?: return null
        return card(
            snapshot,
            title = snapshot.text("coach.bestTime.title"),
            body = snapshot.text("coach.bestTime.body", accuracy, overall),
            action = CoachActionDto(
                CoachActionKind.ENABLE_REMINDER,
                label = snapshot.text("action.remindDaily"),
                hour = hour,
            ),
        )
    }

    companion object {
        const val MIN_LIFT_POINTS = 10
    }
}
