package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.MutableClock
import com.alirezaiyan.vokab.server.TEST_NOW
import com.alirezaiyan.vokab.server.notification.NotificationChannel
import com.alirezaiyan.vokab.server.shared.AdminTopic
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.OpenRouterConfig
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.test.context.ActiveProfiles
import java.math.BigDecimal
import java.time.Duration

@DataJpaTest
@ActiveProfiles("test")
class DailyAiBudgetTest {

    @Autowired private lateinit var repository: AiUsageRepository

    private val clock = MutableClock(TEST_NOW)
    private val channel: NotificationChannel = mockk(relaxed = true)

    private fun budget(repository: AiUsageRepository = this.repository, limit: String = "1") = DailyAiBudget(
        repository, AppProperties(openrouter = OpenRouterConfig(dailyBudgetUsd = BigDecimal(limit))), channel, clock,
    )

    private fun spend(usd: String) {
        repository.saveAndFlush(
            AiUsage(operation = AiOperation.TRANSLATION, model = "m", costUsd = BigDecimal(usd), createdAt = clock.instant()),
        )
    }

    @Test
    fun `calls stop when the day's cost reaches the limit, with one alert, and resume the next day`() {
        val budget = budget()
        spend("0.6")
        budget.check()

        spend("0.4")
        clock.advance(Duration.ofMinutes(2))
        repeat(2) { assertThrows<UpstreamServiceException> { budget.check() } }
        verify(exactly = 1) { channel.send(AdminTopic.ALERTS, any(), any()) }

        clock.advance(Duration.ofDays(1))
        budget.check()
    }

    @Test
    fun `zero means no limit, and a database failure doesn't stop the AI`() {
        spend("50")
        budget(limit = "0").check()

        val broken = mockk<AiUsageRepository> { every { costSince(any()) } throws IllegalStateException("db down") }
        budget(broken).check()
    }
}
