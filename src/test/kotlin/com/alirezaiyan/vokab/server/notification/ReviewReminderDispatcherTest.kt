package com.alirezaiyan.vokab.server.notification

import org.junit.jupiter.api.Assertions.assertEquals
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import com.alirezaiyan.vokab.server.TEST_NOW
import com.alirezaiyan.vokab.server.TEST_TODAY
import com.alirezaiyan.vokab.server.fixedClock
import com.alirezaiyan.vokab.server.user.SubscriptionStatus
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import com.alirezaiyan.vokab.server.study.ProgressStatsDto
import com.alirezaiyan.vokab.server.study.UserProgressService

class ReviewReminderDispatcherTest {

    private lateinit var notificationScheduleRepository: NotificationScheduleRepository
    private lateinit var notificationTypeSelector: NotificationTypeSelector
    private lateinit var notificationContentBuilder: NotificationContentBuilder
    private lateinit var userProgressService: UserProgressService
    private lateinit var pushNotificationService: PushNotificationService

    private val notificationEngagementService: NotificationEngagementService = mockk()
    private lateinit var dispatcher: ReviewReminderDispatcher
    private val meterRegistry = SimpleMeterRegistry()

    @BeforeEach
    fun setUp() {
        notificationScheduleRepository = mockk()
        notificationTypeSelector = mockk()
        notificationContentBuilder = mockk()
        userProgressService = mockk()
        pushNotificationService = mockk()
        every { notificationEngagementService.saveLog(any(), any(), any(), any(), any()) } returns 77L
        // Default: a reminder is warranted — not studied today, cards are due
        every { notificationTypeSelector.studiedToday(any()) } returns false
        every { userProgressService.calculateProgressStats(any()) } returns createProgressStats(dueCards = 8)

        dispatcher = ReviewReminderDispatcher(
            notificationScheduleRepository,
            notificationTypeSelector,
            notificationContentBuilder,
            userProgressService,
            PushDelivery(pushNotificationService, notificationEngagementService, fixedClock(), meterRegistry),
            clock = fixedClock(),
        )
    }

    @Test
    fun `should send review reminder when user has opt-in enabled`() {
        // Arrange
        val user = createUser(id = 1L)
        val schedule = createSchedule(user)
        val payload = createPayload()

        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns listOf(schedule)
        every { notificationContentBuilder.build(user, NotificationType.REVIEW_REMINDER) } returns payload
        every {
            pushNotificationService.sendNotificationToUser(
                userId = 1L,
                title = payload.title,
                body = payload.body,
                data = payload.data + (NOTIFICATION_LOG_ID_KEY to "77"),
                expiry = any(),
            )
        } returns listOf(NotificationResponse(success = true))
        every { notificationScheduleRepository.save(any()) } returns schedule

        // Act
        dispatcher.dispatchForCurrentHour()

        // Assert
        verify(exactly = 1) {
            pushNotificationService.sendNotificationToUser(
                userId = 1L,
                title = payload.title,
                body = payload.body,
                data = payload.data + (NOTIFICATION_LOG_ID_KEY to "77"),
                expiry = any(),
            )
        }
        verify(exactly = 1) {
            notificationEngagementService.saveLog(1L, "REVIEW_REMINDER", payload.title, payload.body, payload.data)
        }
        assertEquals(1.0, meterRegistry.counter("notifications.sent", "type", "REVIEW_REMINDER").count())
    }

    @Test
    fun `should not remind a user who already studied today`() {
        val user = createUser(id = 1L)
        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns listOf(createSchedule(user))
        every { notificationTypeSelector.studiedToday(user) } returns true

        dispatcher.dispatchForCurrentHour()

        verify(exactly = 0) { pushNotificationService.sendNotificationToUser(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `should not remind a user with no cards due`() {
        val user = createUser(id = 1L)
        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns listOf(createSchedule(user))
        every { userProgressService.calculateProgressStats(1L) } returns createProgressStats(dueCards = 0)

        dispatcher.dispatchForCurrentHour()

        verify(exactly = 0) { pushNotificationService.sendNotificationToUser(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `dispatchForCurrentHour targets the UTC hour of the injected clock`() {
        val user = createUser(id = 1L)
        val schedule = createSchedule(user)
        val dispatcherAt18 = ReviewReminderDispatcher(
            notificationScheduleRepository,
            notificationTypeSelector,
            notificationContentBuilder,
            userProgressService,
            PushDelivery(pushNotificationService, notificationEngagementService, fixedClock(), meterRegistry),
            clock = fixedClock(Instant.parse("2026-06-17T18:05:00Z")),
        )
        // Strict mock: only hour 18 is stubbed, any other hour throws
        every { notificationScheduleRepository.findUsersForReviewReminders(18) } returns listOf(schedule)
        every { notificationContentBuilder.build(user, NotificationType.REVIEW_REMINDER) } returns createPayload()
        every { pushNotificationService.sendNotificationToUser(1L, any(), any(), any(), any(), any(), any()) } returns
            listOf(NotificationResponse(success = true))
        every { notificationScheduleRepository.save(any()) } returns schedule

        dispatcherAt18.dispatchForCurrentHour()

        verify(exactly = 1) { pushNotificationService.sendNotificationToUser(1L, any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `should update lastSentDate after successful send`() {
        // Arrange
        val user = createUser(id = 1L)
        val schedule = createSchedule(user)
        val payload = createPayload()

        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns listOf(schedule)
        every { notificationContentBuilder.build(user, NotificationType.REVIEW_REMINDER) } returns payload
        every {
            pushNotificationService.sendNotificationToUser(
                userId = 1L, title = any(), body = any(), data = any(),
                expiry = any(),
            )
        } returns listOf(NotificationResponse(success = true))
        every { notificationScheduleRepository.save(any()) } returns schedule

        // Act
        dispatcher.dispatchForCurrentHour()

        // Assert
        verify {
            notificationScheduleRepository.save(match { it.lastSentDate == TEST_TODAY })
        }
    }

    @Test
    fun `should process nothing when no users have review reminders enabled`() {
        // Arrange
        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns emptyList()

        // Act
        dispatcher.dispatchForCurrentHour()

        // Assert
        verify(exactly = 0) { notificationContentBuilder.build(any(), any()) }
        verify(exactly = 0) { pushNotificationService.sendNotificationToUser(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `should continue dispatching remaining users when one fails`() {
        // Arrange
        val user1 = createUser(id = 7L, email = "user1@test.com")
        val user2 = createUser(id = 8L, email = "user2@test.com")
        val schedule1 = createSchedule(user1, id = 1L)
        val schedule2 = createSchedule(user2, id = 2L)
        val payload = createPayload()

        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns listOf(schedule1, schedule2)

        // First user throws, second user succeeds
        every { notificationContentBuilder.build(user1, NotificationType.REVIEW_REMINDER) } throws RuntimeException("Build failed")
        every { notificationContentBuilder.build(user2, NotificationType.REVIEW_REMINDER) } returns payload
        every {
            pushNotificationService.sendNotificationToUser(
                userId = 8L,
                title = any(),
                body = any(),
                data = any(),
                expiry = any(),
            )
        } returns listOf(NotificationResponse(success = true))
        every { notificationScheduleRepository.save(any()) } returns schedule2

        // Act
        dispatcher.dispatchForCurrentHour()

        // Assert — second user was still dispatched despite first user failing
        verify(exactly = 1) {
            pushNotificationService.sendNotificationToUser(
                userId = 8L,
                title = any(),
                body = any(),
                data = any(),
                expiry = any(),
            )
        }
    }

    @Test
    fun `should dispatch to all users when multiple schedules exist`() {
        // Arrange
        val users = (10L..12L).map { id -> createUser(id = id, email = "user$id@test.com") }
        val schedules = users.mapIndexed { i, user -> createSchedule(user, id = i.toLong() + 10) }
        val payload = createPayload()

        every { notificationScheduleRepository.findUsersForReviewReminders(any()) } returns schedules
        every { notificationScheduleRepository.save(any()) } returnsArgument 0
        schedules.forEachIndexed { i, _ ->
            every { notificationContentBuilder.build(users[i], NotificationType.REVIEW_REMINDER) } returns payload
            every {
                pushNotificationService.sendNotificationToUser(
                    userId = users[i].id!!,
                    title = any(),
                    body = any(),
                    data = any(),
                    expiry = any(),
                )
            } returns listOf(NotificationResponse(success = true))
        }

        // Act
        dispatcher.dispatchForCurrentHour()

        // Assert
        verify(exactly = 3) { pushNotificationService.sendNotificationToUser(any(), any(), any(), any(), any(), any(), any()) }
    }

    // ── Factory functions ──────────────────────────────────────────────────────

    private fun createUser(
        id: Long = 1L,
        email: String = "test@example.com",
        name: String = "Test User"
    ): User = User(
        id = id,
        email = email,
        name = name,
        subscriptionStatus = SubscriptionStatus.FREE,
        currentStreak = 3,
        longestStreak = 3,
        active = true,
        createdAt = TEST_NOW,
        updatedAt = TEST_NOW
    )

    private fun createSchedule(
        user: User,
        id: Long = 1L
    ): NotificationSchedule = NotificationSchedule(
        id = id,
        user = user,
        optimalSendHour = 18,
        consecutiveIgnores = 0
    )

    private fun createProgressStats(dueCards: Int): ProgressStatsDto = ProgressStatsDto(
        totalWords = 20,
        dueCards = dueCards,
        level0Count = 0,
        level1Count = 0,
        level2Count = 0,
        level3Count = 0,
        level4Count = 0,
        level5Count = 0,
        level6Count = 0
    )

    private fun createPayload(): NotificationPayload = NotificationPayload(
        title = "Time to Review!",
        body = "You have words due for review.",
        data = mapOf("type" to "review_reminder", "deep_link" to "vokab://review"),
        type = NotificationType.REVIEW_REMINDER
    )
}
