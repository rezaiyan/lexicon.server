package com.alirezaiyan.vokab.server.user

import com.alirezaiyan.vokab.server.shared.bestEffort
import com.alirezaiyan.vokab.server.notification.NotificationSchedule
import com.alirezaiyan.vokab.server.notification.NotificationScheduleRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import com.alirezaiyan.vokab.server.notification.NotificationEngagementService
import com.alirezaiyan.vokab.server.notification.NotificationTimingService

private val logger = KotlinLogging.logger {}

@Service
class UserSettingsService(
    private val repo: UserSettingsRepository,
    private val notificationScheduleRepository: NotificationScheduleRepository,
    private val notificationEngagementService: NotificationEngagementService,
    private val userRepository: UserRepository,
    private val notificationTimingService: NotificationTimingService,
) {
    @Transactional(readOnly = true)
    fun get(userId: Long): SettingsDto {
        val user = userRepository.getReferenceById(userId)
        val s = repo.findByUser(user) ?: repo.save(UserSettings(user = user))
        val schedule = notificationScheduleRepository.findByUser(user)
        val engagementStats = user.id?.let {
            bestEffort("Notification engagement stats for user=$it") {
                notificationEngagementService.getEngagementStats(it)
            }
        }
        return s.toDto(schedule, engagementStats)
    }

    @Transactional
    fun update(userId: Long, dto: SettingsDto): SettingsDto {
        val user = userRepository.getReferenceById(userId)
        val current = repo.findByUser(user) ?: UserSettings(user = user)
        current.languageCode = dto.languageCode
        current.themeMode = dto.themeMode
        current.notificationsEnabled = dto.notificationsEnabled
        current.reviewRemindersEnabled = dto.reviewRemindersEnabled
        val chosen = dto.reminderTimeChosen ?: current.reminderTimeChosen
        // Older clients always send a default time: it must not replace one picked on another device
        val time = if (chosen && dto.reminderTimeChosen == null) current.dailyReminderTime else dto.dailyReminderTime
        val sendHourMayChange = chosen != current.reminderTimeChosen || (chosen && time != current.dailyReminderTime)
        current.dailyReminderTime = time
        current.reminderTimeChosen = chosen
        current.notificationFrequency = dto.notificationFrequency
        // Older clients don't send a timezone: keep the stored one. Unknown zone ids are ignored.
        dto.timezone?.takeIf { notificationTimingService.utcOffsetHours(it) != null }
            ?.let { applyTimezone(userId, current, it) }
        val saved = repo.save(current)
        // A picked time must hold from today, not from the next nightly refresh.
        if (sendHourMayChange) notificationTimingService.refreshSendHour(userId)
        return saved.toDto(null, null)
    }

    /** @throws IllegalArgumentException for an unknown zone id (→ 400) */
    @Transactional
    fun updateTimezone(userId: Long, timezone: String) {
        require(notificationTimingService.utcOffsetHours(timezone) != null) { "Unknown timezone" }
        val user = userRepository.getReferenceById(userId)
        val current = repo.findByUser(user) ?: UserSettings(user = user)
        if (applyTimezone(userId, current, timezone)) repo.save(current)
    }

    /** @return whether the stored zone changed */
    private fun applyTimezone(userId: Long, settings: UserSettings, timezone: String): Boolean {
        if (timezone == settings.timezone) return false
        settings.timezone = timezone
        notificationTimingService.applyTimezone(userId, timezone)
        return true
    }
}

private fun UserSettings.toDto(
    schedule: NotificationSchedule?,
    engagementStats: NotificationEngagementService.EngagementStats?
) = SettingsDto(
    languageCode = languageCode,
    themeMode = themeMode,
    notificationsEnabled = notificationsEnabled,
    reviewRemindersEnabled = reviewRemindersEnabled,
    dailyReminderTime = dailyReminderTime,
    reminderTimeChosen = reminderTimeChosen,
    notificationFrequency = notificationFrequency,
    timezone = timezone,
    optimalSendHour = schedule?.optimalSendHour,
    dataConfidence = schedule?.dataConfidence,
    engagementStats = engagementStats?.let { stats ->
        EngagementStatsDto(
            openRatePercent = stats.openRatePercent,
            consecutiveIgnores = stats.consecutiveIgnores,
            suppressedUntil = schedule?.suppressedUntil
        )
    }
)
