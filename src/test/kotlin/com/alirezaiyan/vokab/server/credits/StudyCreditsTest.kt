package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.analytics.AnalyticsSyncService
import com.alirezaiyan.vokab.server.analytics.SyncAnalyticsRequest
import com.alirezaiyan.vokab.server.analytics.SyncReviewEventRequest
import com.alirezaiyan.vokab.server.analytics.SyncSessionRequest
import com.alirezaiyan.vokab.server.auth.AccountDeletionService
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.ActiveProfiles
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** From an uploaded review round to the credit in the wallet, on a clock the test moves. */
@SpringBootTest
@ActiveProfiles("test")
@Import(StudyCreditsTest.MovingClock::class)
class StudyCreditsTest {

    @TestConfiguration
    class MovingClock {
        @Bean
        @Primary
        fun testClock(): Clock = object : Clock() {
            override fun instant(): Instant = now
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
        }
    }

    @Autowired lateinit var sync: AnalyticsSyncService
    @Autowired lateinit var study: StudyCredits
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var helper: TestUserHelper
    @Autowired lateinit var deletion: AccountDeletionService

    private val email = "study-${UUID.randomUUID()}@credits.test"
    private var userId = 0L

    @BeforeEach
    fun setUp() {
        now = Instant.parse("2026-11-01T10:00:00Z")
        userId = join()
        credits.balance(userId)
    }

    @AfterEach
    fun tearDown() = deletion.deleteAccount(userId)

    private fun join() =
        helper.saveAndCommit(User(email = email, name = "Stu Dent", googleId = UUID.randomUUID().toString())).requireId()

    private fun bonus() = credits.balance(userId).bonusBalance

    private fun finishRound(completed: Boolean = true, cards: Int = 1) {
        val at = now.toEpochMilli()
        val session = SyncSessionRequest(
            clientSessionId = UUID.randomUUID().toString(), startedAt = at, endedAt = at, durationMs = 1,
            totalCards = cards, correctCount = cards, incorrectCount = 0, reviewType = "due_cards",
            completedNormally = completed,
            events = List(cards) {
                SyncReviewEventRequest(
                    wordId = 1, wordText = "Brot", wordTranslation = "bread", sourceLanguage = "en",
                    targetLanguage = "de", rating = 2, previousLevel = 0, newLevel = 1, responseTimeMs = 1,
                    reviewedAt = at,
                )
            },
        )
        val synced = sync.syncSessions(userId, SyncAnalyticsRequest(listOf(session))).syncedSessionIds
        assertEquals(listOf(session.clientSessionId), synced)
    }

    @Test
    fun `the first finished round of a day earns a credit, more rounds don't`() {
        val before = bonus()

        finishRound()
        assertEquals(before + 1, bonus(), "in the balance as soon as the upload is answered")
        finishRound()
        assertEquals(before + 1, bonus())
        assertEquals(StudyReward(1, earnedToday = true, earnedThisMonth = 1, monthlyLimit = 12), study.progress(userId))

        now += Duration.ofDays(1)
        assertEquals(false, study.progress(userId)?.earnedToday)
        finishRound()
        assertEquals(before + 2, bonus())
    }

    @Test
    fun `a round left early or without a rated card earns nothing`() {
        val before = bonus()

        finishRound(completed = false)
        finishRound(cards = 0)

        assertEquals(before, bonus())
    }

    @Test
    fun `a month earns at most twelve, the next one starts again`() {
        val before = bonus()

        repeat(20) {
            finishRound()
            now += Duration.ofDays(1)
        }
        assertEquals(before + 12, bonus())

        now = Instant.parse("2026-12-01T00:00:00Z")
        assertEquals(0, study.progress(userId)?.earnedThisMonth)
        finishRound()
        assertEquals(before + 13, bonus())
    }

    @Test
    fun `rounds arriving at the same moment earn one credit`() {
        val before = bonus()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(8) { pool.submit(Callable { start.await(); finishRound() }) }
            start.countDown()
            calls.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(before + 1, bonus())
    }

    @Test
    fun `someone who deleted their account and came back earns again once that month is over`() {
        finishRound()
        deletion.deleteAccount(userId)
        userId = join()
        val before = bonus()

        assertNull(study.progress(userId))
        finishRound()
        assertEquals(before, bonus())

        now += Duration.ofDays(31)
        finishRound()
        assertEquals(before + 1, bonus())
    }

    private companion object {
        @Volatile
        var now: Instant = Instant.EPOCH
    }
}
