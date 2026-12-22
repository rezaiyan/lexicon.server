package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.shared.bestEffort
import com.alirezaiyan.vokab.server.user.requireId
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.personName
import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType.*
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import com.alirezaiyan.vokab.server.analytics.LearnerSignals
import com.alirezaiyan.vokab.server.ai.DailyInsightService
import com.alirezaiyan.vokab.server.study.MilestoneDetector
import com.alirezaiyan.vokab.server.ai.AiService
import com.alirezaiyan.vokab.server.study.UserProgressService

private val logger = KotlinLogging.logger {}

data class NotificationPayload(
    val title: String,
    val body: String,
    val data: Map<String, String>,
    val type: NotificationType
)

/**
 * Streak days are UTC days (see StreakService), so the user's local midnight is not the
 * deadline; say how long is left instead.
 */
private fun streakDeadline(now: Instant, texts: PushTexts): String {
    val nextUtcMidnight = LocalDate.ofInstant(now, ZoneOffset.UTC).plusDays(1)
        .atStartOfDay().toInstant(ZoneOffset.UTC)
    val hoursLeft = Duration.between(now, nextUtcMidnight).toHours()
    return if (hoursLeft < 1) texts["streak.soon"] else texts["streak.hours", hoursLeft]
}

private fun biteBody(bite: DueBite?, texts: PushTexts): String = when {
    bite == null -> texts["bite.any"]
    bite.mostlyKnown -> texts["bite.known"]
    else -> texts["bite.new"]
}

/** Longer entries (phrases, sentences) would be cut off in a notification title. */
private const val MAX_TITLE_WORD = 30

/** The push itself is a moment of recall: the word the review opens with. Null without a short enough word. */
private fun wordTitle(bite: DueBite?, texts: PushTexts): String? =
    bite?.firstWord?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TITLE_WORD }?.let { texts["word.title", it] }

private fun biteLink(bite: DueBite?, fallback: String): String =
    bite?.let { "vokab://review/words?ids=${it.wordIds.joinToString(",")}" } ?: fallback

@Service
class NotificationContentBuilder(
    private val aiService: AiService,
    private val userProgressService: UserProgressService,
    private val learnerSignals: LearnerSignals,
    private val dailyInsightService: DailyInsightService,
    private val milestoneDetector: MilestoneDetector,
    private val dueWordQueries: DueWordQueries,
    private val pushLanguage: PushLanguage,
    private val clock: Clock,
) {
    fun build(user: User, type: NotificationType, contentHint: String? = null): NotificationPayload {
        val texts = pushLanguage.textsFor(user.requireId())
        return when (type) {
            STREAK_RISK        -> buildStreakRisk(user, texts)
            PROGRESS_MILESTONE -> buildMilestone(user, texts)
            WEEKLY_PREVIEW     -> buildWeeklyPreview(user, texts)
            DUE_CARDS          -> buildDueCards(user, texts)
            COMEBACK_ALERT     -> buildComebackAlert(user, texts)
            DAILY_INSIGHT      -> buildDailyInsight(user, texts)
            REVIEW_REMINDER    -> buildReviewReminder(user, texts)
            MOTIVATION         -> buildMotivation(user, contentHint, texts)
            ADD_WORDS          -> buildAddWords(texts)
            WORD_RUSH,
            LISTENING          -> buildPracticeNudge(user, type, texts)
            COMEBACK_RESCUE    -> error("Comeback rescue pushes are built from their plan by RescuePushBuilder")
            NONE               -> error("Should not build payload for NONE type")
        }
    }

    private fun buildStreakRisk(user: User, texts: PushTexts): NotificationPayload {
        val stats = userProgressService.calculateProgressStats(user.requireId())
        val deadline = streakDeadline(Instant.now(clock), texts)
        val body = aiCopyOr(texts["streak.body", user.currentStreak, deadline], texts) {
            aiService.generateStreakReminderMessage(user.currentStreak, user.personName, stats)
        }
        return NotificationPayload(
            title = texts["streak.title", user.currentStreak, deadline],
            body = body,
            data = mapOf(
                "type" to "streak_risk",
                "current_streak" to user.currentStreak.toString(),
                "deep_link" to "vokab://review"
            ),
            type = STREAK_RISK
        )
    }

    private fun buildAddWords(texts: PushTexts): NotificationPayload =
        NotificationPayload(
            title = texts["add.title"],
            body = texts["add.body"],
            data = mapOf(
                "type" to "add_words",
                "deep_link" to "vokab://words/add"
            ),
            type = ADD_WORDS
        )

    private fun buildPracticeNudge(user: User, type: NotificationType, texts: PushTexts): NotificationPayload {
        val history = bestEffort("Practice history for user=${user.id}") {
            learnerSignals.practiceHistory(user.requireId())
        }
        return practiceNudgePayload(type, history, Instant.now(clock), texts)
    }

    private fun buildDueCards(user: User, texts: PushTexts): NotificationPayload {
        val stats = userProgressService.calculateProgressStats(user.requireId())
        val primaryLang = bestEffort("Primary language for user=${user.id}") {
            learnerSignals.primaryTargetLanguage(user.requireId())
        }?.let(texts::languageName)
        val bite = dueBite(user)
        return NotificationPayload(
            title = wordTitle(bite, texts)
                ?: primaryLang?.let { texts["due.title", it] }
                ?: texts["due.title.any"],
            body = listOfNotNull(bite?.let { size(it, primaryLang, texts) }, biteBody(bite, texts)).joinToString(" "),
            data = mapOf(
                "type" to "due_cards",
                "due_count" to stats.dueCards.toString(),
                "deep_link" to biteLink(bite, fallback = "vokab://review/due")
            ),
            type = DUE_CARDS
        )
    }

    private fun size(bite: DueBite, language: String?, texts: PushTexts): String =
        if (language == null) {
            texts.count("size", bite.wordIds.size, bite.minutes)
        } else {
            texts.count("due.size", bite.wordIds.size, language, bite.minutes)
        }

    /**
     * The few words a due push offers instead of the whole backlog; null when none are due or
     * the lookup fails, and the push then opens the due review without promising a size.
     */
    private fun dueBite(user: User): DueBite? =
        bestEffort("Due words for user=${user.id}") {
            DueBite.pick(dueWordQueries.dueWords(user.requireId(), clock.millis()))
        }

    private fun buildComebackAlert(user: User, texts: PushTexts): NotificationPayload {
        val word = learnerSignals.topDifficultWord(user.requireId()) ?: return buildFallbackInsight(texts)
        return NotificationPayload(
            title = texts["rematch.title", word.wordText],
            body = texts["rematch.body"],
            data = mapOf(
                "type" to "comeback_alert",
                "word_id" to word.wordId.toString(),
                "word_text" to word.wordText,
                "deep_link" to "vokab://word/${word.wordId}"
            ),
            type = COMEBACK_ALERT
        )
    }

    private fun buildWeeklyPreview(user: User, texts: PushTexts): NotificationPayload {
        val report = learnerSignals.weeklyReport(user.requireId())
        val known = report.wordsMastered
        val changePercent = report.changePercent ?: 0.0
        val trend = when {
            changePercent > 5  -> texts["week.up", changePercent.toInt()]
            changePercent < -5 -> texts["week.down", (-changePercent).toInt()]
            else -> texts["week.steady"]
        }
        return NotificationPayload(
            title = texts["week.title"],
            body = if (known == 0) {
                texts["week.numbers", report.cardsReviewed, report.accuracyPercent.toInt(), trend]
            } else {
                texts.count("week.known", known)
            },
            data = mapOf(
                "type" to "weekly_preview",
                "deep_link" to "vokab://stats/weekly"
            ),
            type = WEEKLY_PREVIEW
        )
    }

    private fun buildMilestone(user: User, texts: PushTexts): NotificationPayload {
        val milestone = milestoneDetector.getPendingMilestone(user)
            ?: return buildFallbackInsight(texts)
        val body = aiCopyOr(texts["milestone.${milestone.type}.body"], texts) {
            aiService.generateMilestoneMessage(milestone, user.personName)
        }
        return NotificationPayload(
            title = texts["milestone.${milestone.type}.title", milestone.value],
            body = body,
            data = mapOf(
                "type" to "milestone",
                "milestone_type" to milestone.type,
                "deep_link" to "vokab://stats/progress"
            ),
            type = PROGRESS_MILESTONE
        )
    }

    private fun buildDailyInsight(user: User, texts: PushTexts): NotificationPayload {
        val insight = dailyInsightService.generateDailyInsightForUser(user)
            ?: return buildFallbackInsight(texts)
        return NotificationPayload(
            title = texts["insight.title"],
            body = insight.insightText,
            data = mapOf(
                "type" to "daily_insight",
                "insight_id" to insight.id.toString(),
                "deep_link" to "vokab://insights"
            ),
            type = DAILY_INSIGHT
        )
    }

    private fun buildReviewReminder(user: User, texts: PushTexts): NotificationPayload {
        val bite = dueBite(user)
        val body = if (bite != null) {
            "${size(bite, language = null, texts)} ${biteBody(bite, texts)}"
        } else {
            texts["review.body"]
        }
        return NotificationPayload(
            title = wordTitle(bite, texts) ?: texts["review.title"],
            body = body,
            data = mapOf(
                "type" to "review_reminder",
                "deep_link" to biteLink(bite, fallback = "vokab://review")
            ),
            type = REVIEW_REMINDER
        )
    }

    /**
     * AI-advised re-engagement push. contentHint picks the angle; all copy is pre-written, and none of it
     * blames the learner for being away or promises what a review can't give.
     */
    private fun buildMotivation(user: User, contentHint: String?, texts: PushTexts): NotificationPayload {
        val dueCards = bestEffort("Progress stats for user=${user.id}") {
            userProgressService.calculateProgressStats(user.requireId())
        }?.dueCards ?: 0
        val streak = user.currentStreak

        val (key, number) = when (contentHint) {
            "loss_aversion" -> if (streak > 0) "nudge.streak" to streak else "nudge.refresh" to 0
            "curiosity" -> (if (dueCards > 0) "nudge.curious.due" else "nudge.curious") to dueCards
            "social_proof" -> "nudge.small" to 0
            "fresh_start" -> "nudge.fresh" to 0
            "achievement" -> (if (dueCards > 0) "nudge.step.due" else "nudge.step") to dueCards
            else -> "nudge" to 0
        }

        return NotificationPayload(
            title = texts["$key.title", number],
            body = texts["$key.body", number],
            data = mapOf(
                "type" to "motivation",
                "deep_link" to "vokab://review"
            ),
            type = MOTIVATION
        )
    }

    private fun buildFallbackInsight(texts: PushTexts): NotificationPayload {
        return NotificationPayload(
            title = texts["fallback.title"],
            body = texts["fallback.body"],
            data = mapOf("type" to "daily_insight", "deep_link" to "vokab://insights"),
            type = DAILY_INSIGHT
        )
    }

    /**
     * AI-written copy, or [fallback] when the AI is unavailable: the notification still goes out.
     * The prompts are written and tested for English only, so other languages get the fallback.
     */
    private inline fun aiCopyOr(fallback: String, texts: PushTexts, generate: () -> String): String =
        try {
            if (texts.isEnglish) generate() else fallback
        } catch (e: UpstreamServiceException) {
            logger.warn { "AI notification copy unavailable, using fallback: ${e.message}" }
            fallback
        }
}
