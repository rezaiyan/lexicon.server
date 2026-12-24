package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalTime
import com.alirezaiyan.vokab.server.user.requireId
import com.alirezaiyan.vokab.server.ai.DailyInsightService
import com.alirezaiyan.vokab.server.notification.rescue.ComebackRescue
import com.alirezaiyan.vokab.server.notification.rescue.ComebackRescueService
import com.alirezaiyan.vokab.server.notification.rescue.RescuePushBuilder

private val logger = KotlinLogging.logger {}

@Service
@Suppress("LongParameterList") // Spring-injected collaborators, one per notification concern
class SmartNotificationDispatcher(
    private val notificationScheduleRepository: NotificationScheduleRepository,
    private val notificationTypeSelector: NotificationTypeSelector,
    private val notificationContentBuilder: NotificationContentBuilder,
    private val pushDelivery: PushDelivery,
    private val notificationEngagementService: NotificationEngagementService,
    private val dailyInsightService: DailyInsightService,
    private val comebackRescueService: ComebackRescueService,
    private val clock: Clock,
) {
    fun dispatchForCurrentHour() {
        val hour = LocalTime.now(clock).hour
        val schedules = notificationScheduleRepository.findUsersToNotifyAtHour(hour)
        logger.info { "Smart dispatch: hour=$hour, candidates=${schedules.size}" }

        for (schedule in schedules) {
            runCatching { dispatchForUser(schedule) }
                .onFailure { logger.error(it) { "Dispatch failed for user=${schedule.user.id}" } }
        }
    }

    /**
     * Evening streak saver: one push to streak holders whose streak ends with today, sent at
     * the latest daytime hour for them that still leaves time before the streak day ends.
     * Runs alongside [dispatchForCurrentHour] and doesn't count against its one-a-day limit:
     * for a user with a streak at stake this is the push most worth getting.
     */
    fun dispatchStreakSaversForCurrentHour() {
        val hour = LocalTime.now(clock).hour
        val offsets = TIMEZONE_OFFSETS.filter { streakSaverUtcHour(it) == hour }
        if (offsets.isEmpty()) return

        val today = LocalDate.now(clock)
        val schedules = notificationScheduleRepository.findStreakSaverCandidates(offsets, MIN_STREAK_TO_SAVE)
        logger.info { "Streak saver dispatch: hour=$hour, offsets=$offsets, candidates=${schedules.size}" }

        for (schedule in schedules) {
            runCatching {
                val alreadyWarned = schedule.lastSentDate == today &&
                    schedule.lastSentType == NotificationType.STREAK_RISK.name
                if (alreadyWarned || !notificationTypeSelector.streakEndsTonight(schedule.user)) return@runCatching
                sendAndRecord(schedule, NotificationType.STREAK_RISK, contentHint = null)
            }.onFailure { logger.error(it) { "Streak saver failed for user=${schedule.user.id}" } }
        }
    }

    private fun dispatchForUser(schedule: NotificationSchedule) {
        val user   = schedule.user
        val userId = user.id ?: error("User id is null for schedule=${schedule.id}")

        val segment        = schedule.engagementSegment
        val isColdOrDormant = segment == "COLD" || segment == "DORMANT"
        val studiedToday   = notificationTypeSelector.studiedToday(user)

        // A learner in an early lapse gets the rescue planned for them tonight. It outranks every
        // other push, the COLD/DORMANT AI decision included: it exists for exactly this day.
        if (!studiedToday) {
            comebackRescueService.sendablePlan(userId)?.let { rescue ->
                sendRescue(schedule, rescue)
                return
            }
        }

        // COLD/DORMANT users: honour AI decision first — unless they came back today on their
        // own, when a "come back" push would be wrong (the selector handles them instead)
        if (isColdOrDormant && !studiedToday) {
            when (schedule.aiAction) {
                "pause" -> {
                    val pauseDays = schedule.aiIntervalDays?.toLong() ?: 3L
                    notificationScheduleRepository.findByUserId(userId)?.let { s ->
                        s.suppressedUntil = LocalDate.now(clock).plusDays(pauseDays)
                        notificationScheduleRepository.save(s)
                    }
                    logger.debug { "AI pause for user=$userId for ${pauseDays}d" }
                    return
                }
                "motivate" -> {
                    sendAndRecord(schedule, NotificationType.MOTIVATION, schedule.aiContentHint)
                    return
                }
                // "send" or null → fall through to rule-based selection
            }
        }

        val type = notificationTypeSelector.selectType(user, schedule)
        if (type == NotificationType.NONE) {
            logger.debug { "No notification selected for user=$userId" }
            // Nothing worth interrupting an active learner for, but keep their in-app insight
            // card current without a visible push
            if (studiedToday) dailyInsightService.refreshInsightSilently(user)
            return
        }

        sendAndRecord(schedule, type, contentHint = null)
    }

    private fun sendAndRecord(
        schedule: NotificationSchedule,
        type: NotificationType,
        contentHint: String?
    ) {
        val payload = notificationContentBuilder.build(schedule.user, type, contentHint)
        if (payload == null) {
            logger.info { "Nothing to say for type=$type to user=${schedule.user.id}, sending nothing" }
            return
        }
        deliver(schedule, payload)
    }

    private fun sendRescue(schedule: NotificationSchedule, rescue: ComebackRescue) {
        val delivery = deliver(schedule, RescuePushBuilder.build(rescue)) ?: return
        comebackRescueService.markSent(requireNotNull(rescue.id), delivery.logId)
    }

    /** Pushes [payload] and records it on the schedule; the delivery when a device got it. */
    private fun deliver(schedule: NotificationSchedule, payload: NotificationPayload): PushDelivery.Delivery? {
        val delivery = pushDelivery.send(schedule.user.requireId(), payload) ?: return null
        notificationEngagementService.recordSend(schedule, payload.type.name, currentLogId = delivery.logId)
        return delivery
    }

    companion object {
        /** Streaks of a single day aren't worth an extra evening interruption. */
        const val MIN_STREAK_TO_SAVE = 2

        private val TIMEZONE_OFFSETS = -12..14
        private const val EARLIEST_UTC_HOUR = 10
        /** Dispatch runs at :00 and :30, so this leaves 3.5–4 hours before the streak day ends. */
        private const val LATEST_UTC_HOUR = 20
        private val DAYTIME_LOCAL_HOURS = 8..21

        /**
         * The UTC hour users at [offsetHrs] get the streak saver: the latest hour of the UTC
         * streak day that is still daytime for them, or null when none is.
         */
        fun streakSaverUtcHour(offsetHrs: Int): Int? =
            (LATEST_UTC_HOUR downTo EARLIEST_UTC_HOUR).firstOrNull { utcHour ->
                (utcHour + offsetHrs + 24) % 24 in DAYTIME_LOCAL_HOURS
            }
    }
}
