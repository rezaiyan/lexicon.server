package com.alirezaiyan.vokab.server.analytics

import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class BehaviourViewsTest {

    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var appEventRepository: AppEventRepository
    @Autowired lateinit var jdbc: JdbcTemplate

    @Test
    fun `v_user_funnel shows how far a person got and v_screen_usage what they opened`() {
        val user = userRepository.saveAndFlush(User(email = "funnel@test.com", name = "Funnel"))
        val id = user.requireId()
        val signedUp = user.createdAt
        fun event(name: String, at: Instant, properties: String? = null) =
            AppEvent(userId = id, eventName = name, properties = properties, platform = "iOS", clientTimestamp = at)
        appEventRepository.saveAllAndFlush(
            listOf(
                event("onboarding_completed", signedUp),
                event("app_opened", signedUp),
                event("app_opened", signedUp + Duration.ofDays(3)),
                event("screen_view", signedUp, """{"screen":"words"}"""),
            )
        )

        val funnel = jdbc.queryForMap("SELECT * FROM v_user_funnel WHERE user_id = ?", id)

        assertEquals(true, funnel["finished_onboarding"])
        assertEquals(false, funnel["added_a_word"])
        assertEquals(2L, funnel["days_opened"])
        assertEquals(true, funnel["back_in_first_week"])
        assertEquals(false, funnel["saw_paywall"])
        assertEquals("words", jdbc.queryForObject("SELECT screen FROM v_screen_usage WHERE platform = 'iOS'", String::class.java))
    }

    @Test
    fun `behaviour views leave out the CI and showcase accounts`() {
        val id = userRepository.saveAndFlush(User(email = "views@test.vokab.dev", name = "CI")).requireId()
        appEventRepository.saveAndFlush(
            AppEvent(
                userId = id, eventName = "screen_view", properties = """{"screen":"ci-only"}""",
                platform = "CI", clientTimestamp = Instant.now(),
            )
        )

        fun count(where: String) = jdbc.queryForObject("SELECT COUNT(*) FROM $where", Long::class.java)

        assertEquals(0L, count("v_event_usage WHERE platform = 'CI'"))
        assertEquals(0L, count("v_screen_usage WHERE screen = 'ci-only'"))
        assertEquals(0L, count("v_user_funnel WHERE user_id = $id"))
    }
}
