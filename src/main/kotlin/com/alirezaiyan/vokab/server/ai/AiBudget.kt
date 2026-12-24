package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.notification.NotificationChannel
import com.alirezaiyan.vokab.server.shared.AdminTopic
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.shared.bestEffort
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val logger = KotlinLogging.logger {}

/** Asked before every model call. */
fun interface AiBudget {
    /** @throws UpstreamServiceException when no more may be spent today */
    fun check()
}

/**
 * Stops all AI calls for the rest of the UTC day once `ai_usage` adds up to
 * `app.openrouter.daily-budget-usd`, and tells the admin once. The total comes from the database, so
 * it survives restarts and counts every server; it is re-read at most once per [REFRESH], so calls
 * already under way can overshoot a little. Fails open: bookkeeping trouble must not stop the AI.
 */
@Component
class DailyAiBudget(
    private val repository: AiUsageRepository,
    private val appProperties: AppProperties,
    private val adminChannel: NotificationChannel,
    private val clock: Clock,
) : AiBudget {

    private data class Reading(val at: Instant, val day: LocalDate, val spent: BigDecimal)

    @Volatile private var reading: Reading? = null
    @Volatile private var alertedOn: LocalDate? = null

    override fun check() {
        val limit = appProperties.openrouter.dailyBudgetUsd
        if (limit.signum() <= 0) return
        val today = LocalDate.now(clock)
        if (spentOn(today) < limit) return
        alertOnce(today, limit)
        throw UpstreamServiceException("Daily AI budget of $limit USD is used up")
    }

    private fun spentOn(today: LocalDate): BigDecimal {
        val now = Instant.now(clock)
        reading?.takeIf { it.day == today && it.at.plus(REFRESH).isAfter(now) }?.let { return it.spent }
        val spent = bestEffort("Daily AI spend") {
            repository.costSince(today.atStartOfDay(ZoneOffset.UTC).toInstant())
        } ?: BigDecimal.ZERO
        reading = Reading(now, today, spent)
        return spent
    }

    @Synchronized
    private fun alertOnce(today: LocalDate, limit: BigDecimal) {
        if (alertedOn == today) return
        alertedOn = today
        logger.error { "Daily AI budget of $limit USD is used up; AI calls stop until midnight UTC" }
        bestEffort("AI budget alert") {
            adminChannel.send(
                AdminTopic.ALERTS,
                "⚠️ AI budget used up",
                "Today's AI calls cost $limit USD. AI features are off until midnight UTC (AI_DAILY_BUDGET_USD).",
            )
        }
    }

    private companion object {
        val REFRESH: Duration = Duration.ofMinutes(1)
    }
}
