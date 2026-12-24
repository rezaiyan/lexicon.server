package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.analytics.ReviewRoundFinished
import com.alirezaiyan.vokab.server.user.BenefitClaims
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val logger = KotlinLogging.logger {}

/**
 * Credits for studying: the first finished review round of a day earns [CreditProperties.studyReward],
 * up to [CreditProperties.studyRewardMonthlyLimit] a calendar month. Days are UTC, like the streak's, and
 * count when the server hears of them, so a device clock can't earn more.
 */
@Service
class StudyCredits(
    private val creditService: CreditService,
    private val transactions: CreditTransactionRepository,
    private val benefitClaims: BenefitClaims,
    private val properties: CreditProperties,
    private val clock: Clock,
) {
    /** What the learner earned so far; null when there is nothing to earn. */
    @Transactional(readOnly = true)
    fun progress(userId: Long): StudyReward? {
        if (properties.studyReward <= 0 || properties.studyRewardMonthlyLimit <= 0) return null
        // Someone who came back starts earning again when the month of their earlier account is over
        val earlier = benefitClaims.of(userId)
        if (earlier != null && Instant.now(clock).isBefore(earlier.periodEnd)) return null

        val today = LocalDate.now(clock)
        val monthStart = today.withDayOfMonth(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val dayStart = today.atStartOfDay().toInstant(ZoneOffset.UTC)
        val rewards = transactions.findByUserIdAndTypeAndCreatedAtGreaterThanEqual(
            userId, CreditTransactionType.STUDY_REWARD, monthStart,
        )
        return StudyReward(
            credits = properties.studyReward,
            earnedToday = rewards.any { !it.createdAt.isBefore(dayStart) },
            earnedThisMonth = rewards.sumOf { it.bonusDelta },
            monthlyLimit = properties.studyRewardMonthlyLimit,
        )
    }

    /** Pays today's reward unless it was paid already or the month's limit is reached. */
    @Transactional
    fun reward(userId: Long) {
        creditService.balance(userId) // locks the wallet, so two rounds arriving at once can't both be the first
        val progress = progress(userId) ?: return
        if (progress.earnedToday || progress.earnedThisMonth + progress.credits > progress.monthlyLimit) return
        creditService.grantBonus(userId, progress.credits, note = null, type = CreditTransactionType.STUDY_REWARD)
    }
}

data class StudyReward(
    /** Credits a day with a finished review round earns. */
    val credits: Int,
    val earnedToday: Boolean,
    val earnedThisMonth: Int,
    val monthlyLimit: Int,
)

@Component
class StudyRewardListener(private val studyCredits: StudyCredits) {
    /**
     * Not async: the app reads its balance right after the upload, and the new credit should be in it.
     * A failure costs that credit, never the upload.
     */
    @EventListener
    fun on(event: ReviewRoundFinished) {
        runCatching { studyCredits.reward(event.userId) }
            .onFailure { logger.error(it) { "Study credit failed for userId=${event.userId}" } }
    }
}
