package com.alirezaiyan.vokab.server.notification

import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.AndroidNotification
import com.google.firebase.messaging.ApnsConfig
import com.google.firebase.messaging.Aps
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import java.time.Clock
import java.time.Duration
import java.time.Instant

interface NotificationMessageBuilder {
    /**
     * With an [expiry] the push is a learning reminder: phones that were off longer never show it,
     * and a newer reminder replaces it instead of piling up next to it.
     */
    fun build(
        token: String,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration? = null,
    ): Message

    /**
     * Data-only message the app handles in the background without showing anything
     * (Android: no notification block; iOS: content-available background push).
     */
    fun buildSilent(token: String, data: Map<String, String>): Message
}

class FirebaseNotificationMessageBuilder(private val clock: Clock) : NotificationMessageBuilder {
    override fun build(
        token: String,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration?,
    ): Message {
        val notification = buildNotification(title, body, imageUrl)
        val enhancedData = enhanceDataWithCategory(data, category)
        
        return Message.builder()
            // setFid() replaces this, but it takes a Firebase Installation ID; clients register FCM
            // registration tokens, so switching needs client changes first
            .apply { @Suppress("DEPRECATION") setToken(token) }
            .setNotification(notification)
            .putAllData(enhancedData)
            .apply { expiry?.let { replaceAndExpire(it) } }
            .build()
    }
    
    override fun buildSilent(token: String, data: Map<String, String>): Message =
        Message.builder()
            .apply { @Suppress("DEPRECATION") setToken(token) }
            .putAllData(data)
            // Normal priority: a background refetch isn't urgent and must not wake the device eagerly
            .setAndroidConfig(AndroidConfig.builder().setPriority(AndroidConfig.Priority.NORMAL).build())
            .setApnsConfig(
                ApnsConfig.builder()
                    // Apple requires priority 5 and push type "background" for content-available pushes
                    .putHeader("apns-push-type", "background")
                    .putHeader("apns-priority", "5")
                    .setAps(Aps.builder().setContentAvailable(true).build())
                    .build()
            )
            .build()

    private fun Message.Builder.replaceAndExpire(expiry: Duration) {
        setAndroidConfig(
            AndroidConfig.builder()
                .setTtl(expiry.toMillis())
                .setCollapseKey(REMINDER_KEY)
                .setNotification(AndroidNotification.builder().setTag(REMINDER_KEY).build())
                .build()
        )
        setApnsConfig(
            ApnsConfig.builder()
                .putHeader("apns-expiration", Instant.now(clock).plus(expiry).epochSecond.toString())
                .putHeader("apns-collapse-id", REMINDER_KEY)
                .setAps(Aps.builder().build())
                .build()
        )
    }

    private fun buildNotification(
        title: String,
        body: String,
        imageUrl: String?
    ): Notification {
        val builder = Notification.builder()
            .setTitle(title)
            .setBody(body)
        
        imageUrl?.let { builder.setImage(it) }
        
        return builder.build()
    }
    
    private fun enhanceDataWithCategory(
        data: Map<String, String>?,
        category: NotificationCategory
    ): Map<String, String> {
        return (data?.toMutableMap() ?: mutableMapOf()).apply {
            put("category", category.value)
        }
    }

    private companion object {
        /** One reminder on the phone at a time, whatever its type. */
        const val REMINDER_KEY = "reminder"
    }
}
