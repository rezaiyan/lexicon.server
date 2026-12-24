package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.fixedClock
import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class PushDeliveryTest {

    private val pushNotificationService: PushNotificationService = mockk()
    private val engagementService: NotificationEngagementService = mockk {
        every { saveLog(any(), any(), any(), any(), any()) } returns 1L
    }

    private fun expiryAt(now: String, type: NotificationType): Duration {
        val expiry = slot<Duration>()
        every {
            pushNotificationService.sendNotificationToUser(any(), any(), any(), any(), any(), any(), capture(expiry))
        } returns listOf(NotificationResponse(success = true))

        PushDelivery(pushNotificationService, engagementService, fixedClock(Instant.parse(now)), SimpleMeterRegistry())
            .send(1L, NotificationPayload("t", "b", emptyMap(), type))
        return expiry.captured
    }

    @Test
    fun `a streak push is gone when the streak day ends and other reminders after six hours`() {
        assertEquals(Duration.ofMinutes(210), expiryAt("2026-06-17T20:30:00Z", NotificationType.STREAK_RISK))
        assertEquals(Duration.ofHours(6), expiryAt("2026-06-17T20:30:00Z", NotificationType.DUE_CARDS))
    }
}
