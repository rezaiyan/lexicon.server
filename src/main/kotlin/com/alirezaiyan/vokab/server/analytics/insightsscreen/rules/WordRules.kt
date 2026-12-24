package com.alirezaiyan.vokab.server.analytics.insightsscreen.rules

import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachActionKind
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachCardDto
import com.alirezaiyan.vokab.server.analytics.insightsscreen.CoachRule
import com.alirezaiyan.vokab.server.analytics.insightsscreen.LearnerSnapshot
import com.alirezaiyan.vokab.server.analytics.insightsscreen.MASTERED_LEVEL
import com.alirezaiyan.vokab.server.analytics.insightsscreen.MAX_ACTION_WORDS
import com.alirezaiyan.vokab.server.analytics.insightsscreen.WordRef
import com.alirezaiyan.vokab.server.analytics.insightsscreen.card
import com.alirezaiyan.vokab.server.analytics.insightsscreen.countText
import com.alirezaiyan.vokab.server.analytics.insightsscreen.gatedAccuracyPct
import com.alirezaiyan.vokab.server.analytics.insightsscreen.lastDays
import com.alirezaiyan.vokab.server.analytics.insightsscreen.reviewsIn
import com.alirezaiyan.vokab.server.analytics.insightsscreen.stageBuckets
import com.alirezaiyan.vokab.server.analytics.insightsscreen.text
import kotlin.math.roundToInt
import org.springframework.stereotype.Component

private const val RECENT_DAYS = 7L
private const val MIN_WORDS = 3

private fun LearnerSnapshot.reviewWords(words: List<WordRef>): CoachActionDto {
    val capped = words.take(MAX_ACTION_WORDS)
    return CoachActionDto(
        CoachActionKind.REVIEW_WORDS,
        label = countText("action.reviewWords", capped.size),
        wordIds = capped.map { it.id },
    )
}

/**
 * Words whose latest review in the last 7 days was a demotion. Words that dropped and then recovered
 * within the window are excluded on purpose: they no longer need a refresh.
 */
@Component
class SlippingWordsRule : CoachRule {
    override val type = "SLIPPING_WORDS"
    override val priority = 90

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        val slipping = snapshot.reviewsIn(snapshot.lastDays(RECENT_DAYS))
            .groupBy { it.wordId }
            .mapNotNull { (_, facts) -> facts.maxBy { it.reviewedAt }.takeIf { it.newLevel < it.previousLevel } }
            .sortedBy { it.reviewedAt }
            .map { WordRef(it.wordId, it.wordText) }
        if (slipping.size < MIN_WORDS) return null
        return card(
            snapshot,
            title = snapshot.countText("coach.slippingWords.title", slipping.size),
            body = snapshot.text("coach.slippingWords.body"),
            action = snapshot.reviewWords(slipping),
            words = slipping,
        )
    }
}

@Component
class DifficultWordsRule : CoachRule {
    override val type = "DIFFICULT_WORDS"
    override val priority = 80

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        val hard = snapshot.difficultWords
            .filter { it.accuracyPct < MAX_ACCURACY_PCT && it.reviews >= MIN_REVIEWS }
            .sortedBy { it.accuracyPct }
            .map { WordRef(it.id, it.text) }
        if (hard.size < MIN_WORDS) return null
        return card(
            snapshot,
            title = snapshot.countText("coach.difficultWords.title", hard.size),
            body = snapshot.text("coach.difficultWords.body"),
            action = snapshot.reviewWords(hard),
            words = hard,
        )
    }

    companion object {
        const val MAX_ACCURACY_PCT = 50
        const val MIN_REVIEWS = 3
    }
}

@Component
class LevelBottleneckRule : CoachRule {
    override val type = "LEVEL_BOTTLENECK"
    override val priority = 50

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        val rates = snapshot.stageBuckets()
            .filterKeys { it < MASTERED_LEVEL }
            .mapNotNull { (stage, facts) -> facts.gatedAccuracyPct()?.let { stage to it } }
            .toMap()
        if (rates.size < MIN_STAGES) return null
        val (stage, rate) = rates.minBy { it.value }
        val others = rates.filterKeys { it != stage }.values.average().roundToInt()
        if (others - rate < MIN_GAP_POINTS) return null
        val words = snapshot.stageBuckets().getValue(stage)
            .filter { !it.correct }
            .sortedByDescending { it.reviewedAt }
            .distinctBy { it.wordId }
            .map { WordRef(it.wordId, it.wordText) }
        return card(
            snapshot,
            title = snapshot.text("coach.levelBottleneck.title", stage),
            body = snapshot.text("coach.levelBottleneck.body", rate, others),
            action = snapshot.reviewWords(words),
            words = words,
        )
    }

    companion object {
        const val MIN_STAGES = 3
        const val MIN_GAP_POINTS = 15
    }
}

@Component
class ComebackWinRule : CoachRule {
    override val type = "COMEBACK_WIN"
    override val priority = 40

    override fun evaluate(snapshot: LearnerSnapshot): CoachCardDto? {
        val masteredRecently = snapshot.reviewsIn(snapshot.lastDays(RECENT_DAYS))
            .filter { it.newLevel == MASTERED_LEVEL && it.previousLevel < MASTERED_LEVEL }
            .map { it.wordId }
            .toSet()
        val wins = snapshot.comebackWords.filter { it.id in masteredRecently }
        if (wins.isEmpty()) return null
        return card(
            snapshot,
            title = snapshot.countText("coach.comebackWin.title", wins.size),
            body = snapshot.text("coach.comebackWin.body"),
            action = CoachActionDto(CoachActionKind.NONE),
            words = wins,
        )
    }
}
