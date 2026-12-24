package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

private val logger = KotlinLogging.logger {}

/** Push data key carrying the notification_log id; clients echo it back when the user taps. */
const val NOTIFICATION_LOG_ID_KEY = "notification_log_id"

/** Logs and pushes one learning reminder, so every one of them can be counted and its tap traced. */
@Service
class PushDelivery(
    private val pushNotificationService: PushNotificationService,
    private val notificationEngagementService: NotificationEngagementService,
    private val clock: Clock,
    private val meterRegistry: MeterRegistry,
) {
    data class Delivery(val logId: Long?)

    /** The delivery when a device got [payload], else null. The caller records it on the schedule. */
    fun send(userId: Long, payload: NotificationPayload): Delivery? {
        val type = payload.type.name

        // The log is created before the push so its id can ride in the payload and come back
        // with the tap (POST /notifications/{id}/opened). Without a log we still send — only
        // open tracking for this one notification is lost.
        val logId = runCatching {
            notificationEngagementService.saveLog(
                userId           = userId,
                notificationType = type,
                title            = payload.title,
                body             = payload.body,
                data             = payload.data,
            )
        }.onFailure { e ->
            logger.error(e) { "Notification log persist failed for user=$userId — sending without open tracking" }
        }.getOrNull()

        val data = if (logId != null) payload.data + (NOTIFICATION_LOG_ID_KEY to logId.toString()) else payload.data
        val results = runCatching {
            pushNotificationService.sendNotificationToUser(
                userId = userId,
                title  = payload.title,
                body   = payload.body,
                data   = data,
                expiry = expiryOf(payload.type),
            )
        }.onFailure { discardLog(logId) }.getOrThrow()

        if (results.none { it.success }) {
            discardLog(logId)
            meterRegistry.counter("notifications.failed", "type", type).increment()
            logger.warn { "Push delivery failed for user=$userId, type=$type" }
            return null
        }

        meterRegistry.counter("notifications.sent", "type", type).increment()
        logger.info { "Sent $type to user=$userId" }
        return Delivery(logId)
    }

    /** A streak push is wrong once the streak day (a UTC day) is over; anything else after a few hours. */
    private fun expiryOf(type: NotificationType): Duration {
        if (type != NotificationType.STREAK_RISK) return EXPIRY
        val now = Instant.now(clock)
        return Duration.between(now, now.truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS))
    }

    /** A log for an undelivered push would later count as an ignored notification. */
    private fun discardLog(logId: Long?) {
        if (logId == null) return
        runCatching { notificationEngagementService.deleteLog(logId) }
            .onFailure { e -> logger.error(e) { "Failed to discard notification log=$logId" } }
    }

    private companion object {
        val EXPIRY: Duration = Duration.ofHours(6)
    }
}
