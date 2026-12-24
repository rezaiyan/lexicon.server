package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.user.Platform
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PushWeekQueriesTest {

    @Autowired lateinit var queries: PushWeekQueries
    @Autowired lateinit var pushTokenRepository: PushTokenRepository
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var jdbc: NamedParameterJdbcTemplate

    // Far from any other test's rows
    private val to = Instant.parse("2031-03-10T08:00:00Z")
    private val from = to.minus(Duration.ofDays(7))

    private fun user(): User = userRepository.save(User(email = "week-${System.nanoTime()}@example.com", name = "W"))

    private fun push(user: User, type: String, sentAt: Instant, opened: Boolean = false) {
        jdbc.update(
            """INSERT INTO notification_log (user_id, notification_type, sent_at, opened_at)
               VALUES (:user, :type, :sentAt, CASE WHEN :opened THEN NOW() END)""",
            mapOf("user" to user.id, "type" to type, "sentAt" to sentAt.atOffset(ZoneOffset.UTC), "opened" to opened),
        )
    }

    private fun reviewed(user: User, at: Instant) {
        val session = jdbc.queryForObject(
            SESSION_SQL, mapOf("user" to user.id, "id" to "s-${System.nanoTime()}", "at" to at.toEpochMilli()), Long::class.java,
        )
        jdbc.update(EVENT_SQL, mapOf("user" to user.id, "session" to session, "at" to at.toEpochMilli()))
    }

    @Test
    fun `counts pushes with taps and reviews in the 24 hours after`() {
        val a = user()
        val b = user()
        val sent = from.plus(Duration.ofDays(2))
        push(a, "DUE_CARDS", sent, opened = true)
        reviewed(a, sent.plus(Duration.ofHours(23)))
        push(b, "DUE_CARDS", sent)
        reviewed(b, sent.minus(Duration.ofMinutes(5)))
        reviewed(b, sent.plus(Duration.ofHours(25)))
        push(b, "WEEKLY_PREVIEW", from)
        push(b, "WEEKLY_PREVIEW", to) // not over yet

        assertEquals(
            listOf(
                PushTypeWeek("DUE_CARDS", sent = 2, learners = 2, opened = 1, studied24h = 1),
                PushTypeWeek("WEEKLY_PREVIEW", sent = 1, learners = 1, opened = 0, studied24h = 0),
            ),
            queries.byType(from, to),
        )
    }

    @Test
    fun `lists only active tokens for the audit`() {
        val user = user()
        pushTokenRepository.save(PushToken(user = user, token = "on-${user.id}", platform = Platform.ANDROID))
        pushTokenRepository.save(PushToken(user = user, token = "off-${user.id}", platform = Platform.IOS, active = false))

        val mine = pushTokenRepository.findActiveTokens().filter { it.userId == user.id }

        assertEquals(listOf("on-${user.id}" to "ANDROID"), mine.map { it.token to it.platform })
    }

    private companion object {
        const val SESSION_SQL =
            "INSERT INTO study_sessions (user_id, client_session_id, started_at) VALUES (:user, :id, :at) RETURNING id"
        const val EVENT_SQL = """
            INSERT INTO review_events (session_id, user_id, word_id, rating, previous_level, new_level, reviewed_at)
            VALUES (:session, :user, 1, 1, 0, 1, :at)
        """
    }
}
