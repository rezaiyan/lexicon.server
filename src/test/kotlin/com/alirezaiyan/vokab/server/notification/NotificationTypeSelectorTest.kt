package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.user.requireId
import com.alirezaiyan.vokab.server.TEST_NOW
import com.alirezaiyan.vokab.server.TEST_TODAY
import com.alirezaiyan.vokab.server.fixedClock
import com.alirezaiyan.vokab.server.user.SubscriptionStatus
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.study.DailyActivityRepository
import com.alirezaiyan.vokab.server.analytics.DifficultWordResponse
import com.alirezaiyan.vokab.server.study.ProgressStatsDto
import com.alirezaiyan.vokab.server.analytics.WeeklyReportResponse
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import com.alirezaiyan.vokab.server.analytics.LearnerSignals
import com.alirezaiyan.vokab.server.study.MilestoneDetector
import com.alirezaiyan.vokab.server.study.UserProgressService
import com.alirezaiyan.vokab.server.study.StreakService

class NotificationTypeSelectorTest {

    private lateinit var dailyActivityRepository: DailyActivityRepository
    private lateinit var userProgressService: UserProgressService
    private lateinit var learnerSignals: LearnerSignals
    private lateinit var milestoneDetector: MilestoneDetector
    private lateinit var practiceNudgePolicy: PracticeNudgePolicy
    private val streakService: StreakService = mockk()

    private lateinit var notificationTypeSelector: NotificationTypeSelector

    @BeforeEach
    fun setUp() {
        dailyActivityRepository = mockk()
        userProgressService = mockk()
        learnerSignals = mockk()
        milestoneDetector = mockk()
        practiceNudgePolicy = mockk()
        every { streakService.endsTonight(any()) } returns true
        // Default: no practice nudge due; tests about nudges override this
        every { practiceNudgePolicy.pick(any(), any(), any()) } returns null
        // Default: not studied today; tests about active users override this
        every { dailyActivityRepository.existsByUserAndActivityDate(any(), any()) } returns false
        notificationTypeSelector = NotificationTypeSelector(
            dailyActivityRepository,
            userProgressService,
            learnerSignals,
            milestoneDetector,
            practiceNudgePolicy,
            streakService,
            clock = fixedClock()
        )
    }

    @Test
    fun `selectType should return STREAK_RISK when user has streak and local hour is at least 20 and has not reviewed today`() {
        // Arrange
        // Compute an offset that guarantees (utcHour + offset + 24) % 24 >= 20.
        // We pick offset so that localHour is always exactly 20 by deriving it from the current UTC hour.
        val utcHour = java.time.LocalTime.ofInstant(TEST_NOW, ZoneOffset.UTC).hour
        // We want (utcHour + offset + 24) % 24 == 20, so offset = (20 - utcHour + 24) % 24
        val offset = (20 - utcHour + 24) % 24
        val user = createUser(currentStreak = 5)
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = offset)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.STREAK_RISK, result)
    }

    @Test
    fun `selectType says nothing about a streak that would survive tonight`() {
        val offset = (20 - java.time.LocalTime.ofInstant(TEST_NOW, ZoneOffset.UTC).hour + 24) % 24
        val user = createUser(currentStreak = 5)
        every { streakService.endsTonight(user) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 20)

        val result = notificationTypeSelector.selectType(user, createSchedule(user, timezoneOffsetHrs = offset))

        assertEquals(NotificationTypeSelector.NotificationType.DUE_CARDS, result)
    }

    @Test
    fun `selectType should not return STREAK_RISK when user has no streak even at late local hour`() {
        // Arrange
        val utcHour = java.time.LocalTime.ofInstant(TEST_NOW, ZoneOffset.UTC).hour
        val offset = (20 - utcHour + 24) % 24
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = offset)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { learnerSignals.weeklyReport(user.requireId()) } throws RuntimeException("not monday")
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        val notStreakRisk = result != NotificationTypeSelector.NotificationType.STREAK_RISK
        assert(notStreakRisk) { "Expected any type other than STREAK_RISK but got $result" }
    }

    @Test
    fun `selectType should return PROGRESS_MILESTONE when pending milestone and reviewed today`() {
        // Arrange
        val user = createUser()
        val schedule = createSchedule(user, consecutiveIgnores = 0)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns true
        every { milestoneDetector.hasPendingMilestone(user) } returns true

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.PROGRESS_MILESTONE, result)
    }

    @Test
    fun `selectType should return NONE when user reviewed today and no milestone`() {
        // Arrange
        val user = createUser()
        val schedule = createSchedule(user, consecutiveIgnores = 0)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns true
        every { milestoneDetector.hasPendingMilestone(user) } returns false

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.NONE, result)
    }

    @Test
    fun `selectType should return DUE_CARDS when 5 or more due cards and no streak risk`() {
        // Arrange
        // currentStreak = 0 so streak risk branch is skipped
        val user = createUser(currentStreak = 0)
        // timezoneOffsetHrs = 0 so localHour = UTC hour, which is < 20 at most times;
        // use offset=-4 to further reduce effective hour away from 20
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = -4)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { learnerSignals.weeklyReport(user.requireId()) } throws RuntimeException("not monday")
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 5)

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.DUE_CARDS, result)
    }

    @Test
    fun `selectType should return COMEBACK_ALERT when difficult words exist`() {
        // Arrange
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = -4)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { learnerSignals.weeklyReport(user.requireId()) } throws RuntimeException("not monday")
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns createDifficultWord()

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.COMEBACK_ALERT, result)
    }

    @Test
    fun `selectType should return DAILY_INSIGHT when no other triggers, free or premium`() {
        // Arrange
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = -4)
        val today = TEST_TODAY
        every { dailyActivityRepository.existsByUserAndActivityDate(user, today) } returns false
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { learnerSignals.weeklyReport(user.requireId()) } throws RuntimeException("not monday")
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.DAILY_INSIGHT, result)
    }

    @Test
    fun `selectType should use re-engagement logic when consecutiveIgnores is at least 3`() {
        // Arrange
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 3)
        every { milestoneDetector.hasPendingMilestone(user) } returns true

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert — re-engagement path: milestone present → PROGRESS_MILESTONE
        assertEquals(NotificationTypeSelector.NotificationType.PROGRESS_MILESTONE, result)
    }

    @Test
    fun `selectReEngagementType should prioritize PROGRESS_MILESTONE`() {
        // Arrange
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 5)
        every { milestoneDetector.hasPendingMilestone(user) } returns true

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.PROGRESS_MILESTONE, result)
    }

    @Test
    fun `selectReEngagementType should return DUE_CARDS when milestone not pending and 5 or more due cards`() {
        // Arrange
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 4)
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 5)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null

        // Act
        val result = notificationTypeSelector.selectType(user, schedule)

        // Assert
        assertEquals(NotificationTypeSelector.NotificationType.DUE_CARDS, result)
    }

    @Test
    fun `selectType should return WEEKLY_PREVIEW on Sunday when user has activity`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 0, timezoneOffsetHrs = 0)
        val sunday = NotificationTypeSelector(
            dailyActivityRepository, userProgressService, learnerSignals, milestoneDetector, practiceNudgePolicy,
            streakService, clock = fixedClock(java.time.Instant.parse("2026-06-21T12:00:00Z")),
        )
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { learnerSignals.weeklyReport(user.requireId()) } returns WeeklyReportResponse(
            cardsReviewed = 50,
            previousWeekCardsReviewed = 30,
            changePercent = 66.0,
            accuracyPercent = 80.0,
            wordsMastered = 5,
            totalStudyTimeMs = 120_000L,
            sessionsCount = 3,
            bestDay = null,
            weekStartDate = "2026-06-15",
            weekEndDate = "2026-06-21",
        )

        assertEquals(NotificationTypeSelector.NotificationType.WEEKLY_PREVIEW, sunday.selectType(user, schedule))
    }

    @Test
    fun `selectType should not send a streak holder a reminder after they studied today`() {
        val user = createUser(currentStreak = 9)
        val schedule = createSchedule(user)
        every { dailyActivityRepository.existsByUserAndActivityDate(user, TEST_TODAY) } returns true
        every { milestoneDetector.hasPendingMilestone(user) } returns false

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.NONE, result)
    }

    @Test
    fun `selectType should not use re-engagement content for a suppressed user who studied today`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 4)
        every { dailyActivityRepository.existsByUserAndActivityDate(user, TEST_TODAY) } returns true
        every { milestoneDetector.hasPendingMilestone(user) } returns false

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.NONE, result)
    }

    @Test
    fun `selectType should return ADD_WORDS when the user has no words yet`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, timezoneOffsetHrs = -4)
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(totalWords = 0)

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.ADD_WORDS, result)
    }

    @Test
    fun `selectType should not send DAILY_INSIGHT twice in a row`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, timezoneOffsetHrs = -4, lastSentType = "DAILY_INSIGHT")
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.NONE, result)
    }

    @Test
    fun `selectType should still send DUE_CARDS on consecutive days`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, timezoneOffsetHrs = -4, lastSentType = "DUE_CARDS")
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 12)

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.DUE_CARDS, result)
    }

    @Test
    fun `selectType should send a practice nudge instead of an insight when nothing is due`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, timezoneOffsetHrs = -4)
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 2)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null
        every { practiceNudgePolicy.pick(user, schedule, 20) } returns NotificationTypeSelector.NotificationType.WORD_RUSH

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.WORD_RUSH, result)
    }

    @Test
    fun `selectType should keep due cards ahead of practice nudges`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, timezoneOffsetHrs = -4)
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 8)
        every { practiceNudgePolicy.pick(any(), any(), any()) } returns NotificationTypeSelector.NotificationType.LISTENING

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.DUE_CARDS, result)
    }

    @Test
    fun `selectType should not send a practice nudge to a user who studied today`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user)
        every { dailyActivityRepository.existsByUserAndActivityDate(user, TEST_TODAY) } returns true
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { practiceNudgePolicy.pick(any(), any(), any()) } returns NotificationTypeSelector.NotificationType.WORD_RUSH

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.NONE, result)
    }

    @Test
    fun `re-engagement should offer a practice nudge before a generic insight`() {
        val user = createUser(currentStreak = 0)
        val schedule = createSchedule(user, consecutiveIgnores = 4)
        every { milestoneDetector.hasPendingMilestone(user) } returns false
        every { userProgressService.calculateProgressStats(user.requireId()) } returns createProgressStats(dueCards = 0)
        every { learnerSignals.topDifficultWord(user.requireId()) } returns null
        every { practiceNudgePolicy.pick(user, schedule, 20) } returns NotificationTypeSelector.NotificationType.LISTENING

        val result = notificationTypeSelector.selectType(user, schedule)

        assertEquals(NotificationTypeSelector.NotificationType.LISTENING, result)
    }

    // --- Factory functions ---

    private fun createUser(
        id: Long = 1L,
        email: String = "test@example.com",
        currentStreak: Int = 0,
        longestStreak: Int = 0,
        subscriptionStatus: SubscriptionStatus = SubscriptionStatus.FREE
    ): User = User(
        id = id,
        email = email,
        name = "Test User",
        subscriptionStatus = subscriptionStatus,
        currentStreak = currentStreak,
        longestStreak = longestStreak,
        active = true,
        createdAt = TEST_NOW,
        updatedAt = TEST_NOW
    )

    private fun createSchedule(
        user: User,
        consecutiveIgnores: Int = 0,
        timezoneOffsetHrs: Int = 0,
        lastSentType: String? = null
    ): NotificationSchedule = NotificationSchedule(
        id = 1L,
        user = user,
        consecutiveIgnores = consecutiveIgnores,
        timezoneOffsetHrs = timezoneOffsetHrs,
        lastSentType = lastSentType
    )

    private fun createProgressStats(
        totalWords: Int = 20,
        dueCards: Int = 0,
        level6Count: Int = 0
    ): ProgressStatsDto = ProgressStatsDto(
        totalWords = totalWords,
        dueCards = dueCards,
        level0Count = 0,
        level1Count = 0,
        level2Count = 0,
        level3Count = 0,
        level4Count = 0,
        level5Count = 0,
        level6Count = level6Count
    )

    private fun createDifficultWord(): DifficultWordResponse = DifficultWordResponse(
        wordId = 1L,
        wordText = "Haus",
        wordTranslation = "house",
        sourceLanguage = "de",
        targetLanguage = "en",
        totalReviews = 5,
        errorCount = 3,
        errorRate = 0.6
    )
}
