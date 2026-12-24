package com.alirezaiyan.vokab.server.notification

import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.MessagingErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class FirebaseTokenInvalidationHandlerTest {

    private val pushTokenService: PushTokenService = mockk(relaxed = true)
    private val handler = FirebaseTokenInvalidationHandler(pushTokenService)

    private fun rejection(code: MessagingErrorCode?): FirebaseMessagingException = mockk {
        every { messagingErrorCode } returns code
        every { message } returns "Requested entity was not found."
    }

    @Test
    fun `a token of an uninstalled app is deactivated`() {
        handler.handleInvalidToken(rejection(MessagingErrorCode.UNREGISTERED), "dead")

        verify(exactly = 1) { pushTokenService.deactivateInvalidToken("dead") }
    }

    /** INVALID_ARGUMENT can also mean a bad payload: one broken text must not wipe every device. */
    @ParameterizedTest
    @EnumSource(MessagingErrorCode::class, mode = EnumSource.Mode.EXCLUDE, names = ["UNREGISTERED"])
    fun `any other error keeps the token`(code: MessagingErrorCode) {
        handler.handleInvalidToken(rejection(code), "alive")

        verify(exactly = 0) { pushTokenService.deactivateInvalidToken(any()) }
    }

    @Test
    fun `an error that is not from FCM keeps the token`() {
        handler.handleInvalidToken(rejection(null), "alive")
        handler.handleInvalidToken(IllegalStateException("registration-token-not-registered"), "alive")

        verify(exactly = 0) { pushTokenService.deactivateInvalidToken(any()) }
    }
}
