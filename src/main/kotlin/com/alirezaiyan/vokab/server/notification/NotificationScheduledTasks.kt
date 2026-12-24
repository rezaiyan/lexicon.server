package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.notification.rescue.ComebackRescueScheduler
import com.alirezaiyan.vokab.server.notification.rescue.RescueDigest
import com.alirezaiyan.vokab.server.notification.rescue.RescueGuard
import com.alirezaiyan.vokab.server.shared.NamedLocks
import com.alirezaiyan.vokab.server.user.UserRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

private val logger = KotlinLogging.logger {}

/** Each run claims its period first, so with several servers only one of them does the job. */
@Component
class NotificationScheduledTasks(
    private val userRepository: UserRepository,
    private val notificationTimingService: NotificationTimingService,
    private val smartNotificationDispatcher: SmartNotificationDispatcher,
    private val reviewReminderDispatcher: ReviewReminderDispatcher,
    private val engagementSegmentScheduler: EngagementSegmentScheduler,
    private val comebackRescueScheduler: ComebackRescueScheduler,
    private val rescueGuard: RescueGuard,
    private val rescueDigest: RescueDigest,
    private val locks: NamedLocks,
) {
    @Scheduled(cron = "0 30 0 * * *")          // 00:30 UTC nightly
    fun refreshNotificationSchedules() {
        if (!locks.claimPeriod("job:refreshNotificationSchedules", DAY)) return
        logger.info { "Starting nightly notification schedule refresh" }
        try {
            val activeUsers = userRepository.findAllActiveUsersWithPushTokens()
            notificationTimingService.refreshSchedulesForAllUsers(activeUsers)
            logger.info { "Notification schedule refresh complete — ${activeUsers.size} users processed" }
        } catch (e: Exception) {
            logger.error(e) { "Error in notification schedule refresh" }
        }
    }

    // Pause or resume rescue sends before tonight's plans are built
    @Scheduled(cron = "0 40 0 * * *")          // 00:40 UTC nightly
    fun guardComebackRescues() {
        if (!locks.claimPeriod("job:guardComebackRescues", DAY)) return
        try {
            rescueGuard.evaluate()
        } catch (e: Exception) {
            logger.error(e) { "Error in comeback rescue guard" }
        }
    }

    @Scheduled(cron = "0 0 8 * * MON")         // Mondays 08:00 UTC
    fun sendComebackRescueDigest() {
        if (!locks.claimPeriod("job:sendComebackRescueDigest", DAY)) return
        try {
            rescueDigest.send()
        } catch (e: Exception) {
            logger.error(e) { "Error in comeback rescue digest" }
        }
    }

    // After the timing refresh (send hours are fresh), before the 01:00 dispatch run
    @Scheduled(cron = "0 45 0 * * *")          // 00:45 UTC nightly
    fun planComebackRescues() {
        if (!locks.claimPeriod("job:planComebackRescues", DAY)) return
        try {
            comebackRescueScheduler.planAll()
        } catch (e: Exception) {
            logger.error(e) { "Error in comeback rescue planning" }
        }
    }

    @Scheduled(cron = "0 0 1 * * *")           // 01:00 UTC nightly (after timing refresh)
    fun refreshEngagementSegments() {
        if (!locks.claimPeriod("job:refreshEngagementSegments", DAY)) return
        logger.info { "Starting nightly engagement segment refresh" }
        try {
            engagementSegmentScheduler.refreshAll(userRepository.findAllActiveUsersWithPushTokens())
        } catch (e: Exception) {
            logger.error(e) { "Error in engagement segment refresh" }
        }
    }

    @Scheduled(cron = "0 0/30 * * * *")        // every 30 minutes
    fun dispatchSmartNotifications() {
        if (!locks.claimPeriod("job:dispatchSmartNotifications", HALF_HOUR)) return
        try {
            smartNotificationDispatcher.dispatchForCurrentHour()
        } catch (e: Exception) {
            logger.error(e) { "Error in smart notification dispatch" }
        }
    }

    @Scheduled(cron = "0 0/30 * * * *")        // every 30 minutes
    fun dispatchStreakSavers() {
        if (!locks.claimPeriod("job:dispatchStreakSavers", HALF_HOUR)) return
        try {
            smartNotificationDispatcher.dispatchStreakSaversForCurrentHour()
        } catch (e: Exception) {
            logger.error(e) { "Error in streak saver dispatch" }
        }
    }

    @Scheduled(cron = "0 0/30 * * * *")        // every 30 minutes
    fun dispatchReviewReminders() {
        if (!locks.claimPeriod("job:dispatchReviewReminders", HALF_HOUR)) return
        try {
            reviewReminderDispatcher.dispatchForCurrentHour()
        } catch (e: Exception) {
            logger.error(e) { "Error in review reminder dispatch" }
        }
    }

    private companion object {
        val DAY: Duration = Duration.ofDays(1)
        val HALF_HOUR: Duration = Duration.ofMinutes(30)
    }
}
