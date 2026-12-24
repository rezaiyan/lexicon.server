package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.RateLimitConfig
import com.alirezaiyan.vokab.server.shared.RateLimitExceededException
import com.alirezaiyan.vokab.server.shared.RateLimitProperties
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ConversationControllerTest {

    private val service: ConversationService = mockk()
    private val user: AuthUser = mockk { every { id } returns 7L }
    private val controller = ConversationController(
        service,
        mockk(),
        RateLimitConfig(AppProperties(rateLimit = RateLimitProperties(conversationCalls = 3))),
    )

    @Test
    fun `starting, talking and ending share one limit and a refused call never reaches the service`() {
        every { service.start(any(), any()) } returns mockk()
        every { service.turn(any(), any(), any()) } returns mockk()
        every { service.end(any(), any()) } returns mockk()
        controller.start(user, StartConversationRequest("s-1", "de", "en"))
        controller.turn(user, 1L, ConversationTurnRequest("t-1", "Hallo"))
        controller.end(user, 1L)

        assertThrows<RateLimitExceededException> { controller.start(user, StartConversationRequest("s-2", "de", "en")) }
        assertThrows<RateLimitExceededException> { controller.turn(user, 1L, ConversationTurnRequest("t-2", "Hallo")) }
        assertThrows<RateLimitExceededException> { controller.end(user, 1L) }

        verify(exactly = 1) { service.start(any(), any()) }
        verify(exactly = 1) { service.turn(any(), any(), any()) }
        verify(exactly = 1) { service.end(any(), any()) }
    }
}
