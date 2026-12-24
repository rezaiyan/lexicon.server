package com.alirezaiyan.vokab.server.notification.rescue

import com.alirezaiyan.vokab.server.notification.NotificationChannel
import com.alirezaiyan.vokab.server.notification.PushWeekQueries
import com.alirezaiyan.vokab.server.shared.AdminTopic
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** Weekly Telegram summary of all pushes and the rescue autopilot, so nobody has to open the admin page. */
@Service
class RescueDigest(
    private val pushWeekQueries: PushWeekQueries,
    private val funnelQueries: RescueFunnelQueries,
    private val guardQueries: RescueGuardQueries,
    private val guard: RescueGuard,
    private val adminChannel: NotificationChannel,
    private val clock: Clock,
) {
    fun send() {
        adminChannel.send(
            AdminTopic.DIGESTS,
            "📬 Pushes, last $DAYS days",
            "${pushes()}\n\nComeback rescue\n${rescues()}",
        )
    }

    private fun pushes(): String {
        // Ends a day ago, so every push counted had its full 24 hours
        val to = Instant.now(clock).minus(Duration.ofDays(1))
        val types = pushWeekQueries.byType(to.minus(Duration.ofDays(DAYS)), to)
        if (types.isEmpty()) return "None sent."
        val total = "All: ${types.sumOf { it.sent }} sent, ${types.sumOf { it.opened }} opened, " +
            "${types.sumOf { it.studied24h }} studied within 24h"
        val perType = types.map {
            "${it.type}: ${it.sent} to ${it.learners}, ${it.opened} opened, ${it.studied24h} studied"
        }
        return (listOf(total) + perType).joinToString("\n")
    }

    private fun rescues(): String {
        // Last full week: today's plans haven't gone out yet
        val rows = funnelQueries.funnel(DAYS.toInt(), LocalDate.now(clock).minusDays(1))
        val optOuts = guardQueries.optOutsAfterRescue(Instant.now(clock).minus(Duration.ofDays(DAYS)))
        val state = guard.state()
        val status = state.pausedUntil
            ?.takeIf { state.pausedOn(LocalDate.now(clock)) }
            ?.let { "paused until $it (${state.reason})" }
            ?: "running"

        val treated = rows.filter { it.arm == RescueArm.TREATED }
        val holdout = rows.filter { it.arm == RescueArm.HOLDOUT }
        val activity = if (rows.isEmpty()) {
            "No rescues planned."
        } else {
            val sent = treated.sumOf { it.sent }
            val aiSent = treated.filter { it.source == RescueSource.AI }.sumOf { it.sent }
            listOf(
                "Sent $sent (AI copy $aiSent, template ${sent - aiSent}), " +
                    "opened ${treated.sumOf { it.opened }}, completed ${treated.sumOf { it.completed }}",
                "Back within 24h: pushed ${treated.sumOf { it.returned24h }}/${treated.sumOf { it.planned }}, " +
                    "holdout ${holdout.sumOf { it.returned24h }}/${holdout.sumOf { it.planned }}",
            ).joinToString("\n")
        }
        return listOf(
            activity,
            "Opt-outs after a rescue, these $DAYS days: $optOuts",
            "Autopilot: $status",
        ).joinToString("\n")
    }

    companion object {
        const val DAYS = 7L
    }
}
