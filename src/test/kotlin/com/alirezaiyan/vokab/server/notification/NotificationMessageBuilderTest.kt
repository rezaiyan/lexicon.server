package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.TEST_NOW
import com.alirezaiyan.vokab.server.fixedClock
import com.google.api.client.json.gson.GsonFactory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

class NotificationMessageBuilderTest {

    private val builder = FirebaseNotificationMessageBuilder(fixedClock())

    /** The JSON that goes to FCM. */
    private fun json(expiry: Duration?): String = GsonFactory.getDefaultInstance()
        .toString(builder.build("token", "Title", "Body", null, null, NotificationCategory.SYSTEM, expiry))

    @Test
    fun `a reminder expires and replaces the previous one on both platforms`() {
        val json = json(Duration.ofHours(6))

        assertTrue("\"ttl\":\"21600s\"" in json, json)
        assertTrue("\"tag\":\"reminder\"" in json, json)
        assertTrue("\"apns-expiration\":\"${TEST_NOW.epochSecond + 21600}\"" in json, json)
        assertTrue("\"apns-collapse-id\":\"reminder\"" in json, json)
    }

    @Test
    fun `a push without an expiry is kept until it is read`() {
        val json = json(null)

        assertFalse("ttl" in json, json)
        assertFalse("reminder" in json, json)
    }
}
