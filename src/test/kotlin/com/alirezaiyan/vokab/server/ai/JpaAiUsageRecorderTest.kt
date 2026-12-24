package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.fixedClock
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import com.alirezaiyan.vokab.server.user.requireId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import java.math.BigDecimal

@DataJpaTest
@ActiveProfiles("test")
class JpaAiUsageRecorderTest {

    @Autowired private lateinit var repository: AiUsageRepository

    @Autowired private lateinit var users: UserRepository

    private val meterRegistry = SimpleMeterRegistry()

    @Test
    fun `a call is stored with its tokens and cost and counted in the cost summary`() {
        val recorder = JpaAiUsageRecorder(repository, meterRegistry, fixedClock())

        recorder.record(AiOperation.SUGGEST_VOCABULARY, "anthropic/claude-haiku-4.5", AiUsageReport(800, 2100, BigDecimal("0.0113")))

        val row = repository.findAll().single()
        assertEquals(AiOperation.SUGGEST_VOCABULARY, row.operation)
        assertEquals("anthropic/claude-haiku-4.5", row.model)
        assertEquals(800, row.promptTokens)
        assertEquals(2100, row.completionTokens)
        assertEquals(0, BigDecimal("0.0113").compareTo(row.costUsd))
        val summary = meterRegistry.get("ai.cost.usd").tag("operation", "suggest vocabulary").summary()
        assertEquals(0.0113, summary.totalAmount(), 1e-9)
    }

    @Test
    fun `a call is stored for the signed-in learner, a background call for no one`() {
        val recorder = JpaAiUsageRecorder(repository, meterRegistry, fixedClock())
        val userId = users.saveAndFlush(User(email = "asker@example.com", name = "A")).requireId()

        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken(AuthUser(userId), null)
        recorder.record(AiOperation.TRANSLATION, "m", AiUsageReport(1, 1, null))
        SecurityContextHolder.clearContext()
        recorder.record(AiOperation.DAILY_INSIGHT, "m", AiUsageReport(1, 1, null))

        assertEquals(listOf(userId, null), repository.findAll().sortedBy { it.id }.map { it.userId })
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    @Test
    fun `a call without reported usage is still stored`() {
        val recorder = JpaAiUsageRecorder(repository, meterRegistry, fixedClock())

        recorder.record(AiOperation.TRANSLATION, "m", AiUsageReport(null, null, null))

        assertNull(repository.findAll().single().costUsd)
    }

    @Test
    fun `a storage failure never reaches the AI call`() {
        val failing = mockk<AiUsageRepository> { every { save(any()) } throws IllegalStateException("db down") }

        JpaAiUsageRecorder(failing, meterRegistry, fixedClock())
            .record(AiOperation.TRANSLATION, "m", AiUsageReport(1, 1, BigDecimal.ONE))
    }
}
