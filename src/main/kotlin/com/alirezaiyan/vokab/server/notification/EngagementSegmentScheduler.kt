package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.shared.bestEffort
import com.alirezaiyan.vokab.server.shared.forEachConcurrently
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.notification.EngagementSegmentService.EngagementSegment
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import com.alirezaiyan.vokab.server.user.requireId
import com.alirezaiyan.vokab.server.study.UserProgressService

private val logger = KotlinLogging.logger {}

/**
 * Nightly batch that:
 * 1. Recomputes each user's engagement segment from notification history.
 * 2. For COLD/DORMANT users with a stale or missing AI decision (>7 days old),
 *    calls NotificationAiAdvisor to get a fresh strategy and caches the result.
 *
 * Invoked by ScheduledTasks — not a scheduler itself.
 */
@Service
class EngagementSegmentScheduler(
    private val notificationScheduleRepository: NotificationScheduleRepository,
    private val engagementSegmentService: EngagementSegmentService,
    private val notificationEngagementService: NotificationEngagementService,
    private val notificationAiAdvisor: NotificationAiAdvisor,
    private val userProgressService: UserProgressService,
    private val clock: Clock
) {
    private val aiCacheDays = 7L

    fun refreshAll(users: List<User>) {
        val segmentUpdated = AtomicInteger()
        val aiRefreshed = AtomicInteger()
        val aiSkipped = AtomicInteger()
        // Every other scheduled job waits for this one; whoever isn't asked about tonight is tomorrow
        val aiDeadline = Instant.now(clock).plus(AI_TIME_LIMIT)

        users.forEachConcurrently(PARALLELISM) { user ->
            runCatching {
                val userId = user.id ?: return@runCatching
                val segment = engagementSegmentService.computeSegment(userId)
                saveSegment(userId, segment)
                segmentUpdated.incrementAndGet()

                val isColdOrDormant = segment == EngagementSegment.COLD ||
                    segment == EngagementSegment.DORMANT

                if (isColdOrDormant && Instant.now(clock).isBefore(aiDeadline) && needsAiRefresh(userId)) {
                    val context = buildContext(user, segment)
                    // AI call — intentionally outside any transaction
                    val advice = notificationAiAdvisor.advise(context)
                    if (advice != null) {
                        saveAiAdvice(userId, advice)
                        aiRefreshed.incrementAndGet()
                    }
                } else if (isColdOrDormant) {
                    aiSkipped.incrementAndGet()
                }
            }.onFailure { e ->
                logger.warn(e) { "Segment refresh failed for user=${user.id}" }
            }
        }

        logger.info {
            "Engagement segment refresh complete — users=${users.size}, " +
                "segmentUpdated=$segmentUpdated, aiRefreshed=$aiRefreshed, aiSkipped=$aiSkipped"
        }
    }

    @Transactional
    fun saveSegment(userId: Long, segment: EngagementSegment) {
        notificationScheduleRepository.findByUserId(userId)?.let { schedule ->
            schedule.engagementSegment = segment.name
            schedule.updatedAt = Instant.now(clock)
            notificationScheduleRepository.save(schedule)
        }
    }

    @Transactional(readOnly = true)
    fun needsAiRefresh(userId: Long): Boolean {
        val schedule = notificationScheduleRepository.findByUserId(userId) ?: return false
        val cutoff = Instant.now(clock).minus(aiCacheDays, ChronoUnit.DAYS)
        return schedule.aiDecidedAt?.isBefore(cutoff) ?: true
    }

    @Transactional(readOnly = true)
    fun buildContext(user: User, segment: EngagementSegment): NotificationAiAdvisor.UserNotificationContext {
        val userId = user.requireId()
        val stats7d  = notificationEngagementService.getEngagementStats(userId, windowDays = 7)
        val stats30d = notificationEngagementService.getEngagementStats(userId, windowDays = 30)
        val daysSinceOpen = notificationEngagementService.getDaysSinceLastOpen(userId)
        val dueCards = bestEffort("Due cards for user=${user.id}") {
            userProgressService.calculateProgressStats(user.requireId()).dueCards
        } ?: 0
        val accountAgeDays = ChronoUnit.DAYS.between(user.createdAt, Instant.now(clock))

        return NotificationAiAdvisor.UserNotificationContext(
            userId           = userId,
            segment          = segment.name,
            openRate7dPercent  = stats7d.openRatePercent,
            openRate30dPercent = stats30d.openRatePercent,
            daysSinceLastOpen  = daysSinceOpen,
            currentStreak      = user.currentStreak,
            longestStreak      = user.longestStreak,
            dueCards           = dueCards,
            accountAgeDays     = accountAgeDays
        )
    }

    @Transactional
    fun saveAiAdvice(userId: Long, advice: NotificationAiAdvisor.AiAdvice) {
        notificationScheduleRepository.findByUserId(userId)?.let { schedule ->
            schedule.aiAction       = advice.action
            schedule.aiIntervalDays = advice.intervalDays
            schedule.aiContentHint  = advice.contentHint
            schedule.aiDecidedAt    = Instant.now(clock)
            schedule.updatedAt      = Instant.now(clock)
            notificationScheduleRepository.save(schedule)
            logger.debug {
                "AI advice saved for user=$userId: action=${advice.action}, " +
                    "interval=${advice.intervalDays}d, hint=${advice.contentHint}"
            }
        }
    }

    private companion object {
        /** Below the database pool's 10, so requests still get a connection. */
        const val PARALLELISM = 6
        val AI_TIME_LIMIT: Duration = Duration.ofMinutes(20)
    }
}
