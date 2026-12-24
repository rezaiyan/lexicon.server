package com.alirezaiyan.vokab.server.analytics.insightsscreen.rules

import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionKind
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachCardDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachRule
import com.alirezaiyan.vokab.server.analytics.insightsscreen.LearnerSnapshot
import com.alirezaiyan.vokab.server.analytics.insightsscreen.card
import com.alirezaiyan.vokab.server.analytics.insightsscreen.countText
import com.alirezaiyan.vokab.server.analytics.insightsscreen.lastWeek
import com.alirezaiyan.vokab.server.analytics.insightsscreen.nextMilestone
import com.alirezaiyan.vokab.server.analytics.insightsscreen.reviewsIn
import com.alirezaiyan.vokab.server.analytics.insightsscreen.text
import com.alirezaiyan.vokab.server.analytics.insightsscreen.thisWeek
import org.springframework.stereotype.Component

@Component
class MilestoneNearRule : CoachRule {
    override val type = "MILESTONE_NEAR"
    override val priority = 70

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        val next = nextMilestone(snapshot.masteredTotal)
        val remaining = (next - snapshot.masteredTotal).toInt()
        if (remaining > MAX_REMAINING) return null
        return card(
            snapshot,
            title = snapshot.countText("coach.milestoneNear.title", remaining, next),
            body = snapshot.text("coach.milestoneNear.body"),
            action = CoachActionDto(CoachActionKind.START_REVIEW, label = snapshot.text("action.keepGoing")),
        )
    }

    companion object {
        const val MAX_REMAINING = 10
    }
}

/** Fallback card: always eligible, lowest priority. */
@Component
class WeekTrendRule : CoachRule {
    override val type = "WEEK_TREND"
    override val priority = 10

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto {
        val thisWeek = snapshot.reviewsIn(snapshot.thisWeek()).size
        val lastWeek = snapshot.reviewsIn(snapshot.lastWeek()).size
        val action = CoachActionDto(CoachActionKind.START_REVIEW, label = snapshot.text("action.reviewNow"))
        return when {
            thisWeek == 0 -> card(
                snapshot,
                title = snapshot.text("coach.weekTrend.start.title"),
                body = snapshot.text("coach.weekTrend.start.body"),
                action = action,
            )
            thisWeek >= lastWeek -> card(
                snapshot,
                title = snapshot.countText("coach.weekTrend.title", thisWeek),
                body = if (lastWeek == 0) {
                    snapshot.text("coach.weekTrend.firstWeek.body")
                } else {
                    snapshot.text("coach.weekTrend.ahead.body", thisWeek - lastWeek)
                },
                action = action,
            )
            else -> card(
                snapshot,
                title = snapshot.countText("coach.weekTrend.title", thisWeek),
                body = snapshot.text("coach.weekTrend.behind.body", lastWeek - thisWeek),
                action = action,
            )
        }
    }
}
