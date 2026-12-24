package com.alirezaiyan.vokab.server.notification

import com.google.firebase.messaging.MessagingErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PushTokenAuditTest {

    private val repository: PushTokenRepository = mockk()
    private val tokenService: PushTokenService = mockk(relaxed = true)
    private val sender: NotificationSender = mockk()
    private val audit = PushTokenAudit(repository, tokenService, sender)

    private data class Token(override val token: String, override val userId: Long, override val platform: String) : ActiveToken

    init {
        every { repository.findActiveTokens() } returns listOf(
            Token("alive", 1L, "ANDROID"), Token("dead", 1L, "ANDROID"), Token("dead2", 2L, "ANDROID"),
            Token("unsure", 3L, "IOS"), Token("offline", 4L, "IOS"),
        )
        every { sender.checkTokens(listOf("alive", "dead", "dead2", "unsure", "offline")) } returns listOf(
            null,
            TokenRejection(MessagingErrorCode.UNREGISTERED),
            TokenRejection(MessagingErrorCode.UNREGISTERED),
            TokenRejection(MessagingErrorCode.INVALID_ARGUMENT),
            TokenRejection(null),
        )
    }

    @Test
    fun `reports what FCM says without changing anything`() {
        val report = audit.run(deactivate = false)

        assertEquals(mapOf("OK" to 1, "UNREGISTERED" to 2), report.results["ANDROID"])
        assertEquals(mapOf("INVALID_ARGUMENT" to 1, "OTHER" to 1), report.results["IOS"])
        assertEquals(4, report.accountsBefore)
        assertEquals(3, report.accountsAfter)
        assertEquals(0, report.deactivated)
        verify(exactly = 0) { tokenService.deactivateInvalidToken(any()) }
    }

    @Test
    fun `switches off only the dead tokens when asked to`() {
        assertEquals(2, audit.run(deactivate = true).deactivated)

        verify(exactly = 2) { tokenService.deactivateInvalidToken(match { it.startsWith("dead") }) }
        verify(exactly = 2) { tokenService.deactivateInvalidToken(any()) }
    }
}
