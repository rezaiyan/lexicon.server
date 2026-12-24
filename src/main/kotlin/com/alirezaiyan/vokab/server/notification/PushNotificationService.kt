package com.alirezaiyan.vokab.server.notification

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Duration

private val logger = KotlinLogging.logger {}

@Service
class PushNotificationService(
    private val pushTokenService: PushTokenService,
    private val notificationSender: NotificationSender
) {
    
    /** [expiry] marks a push that goes stale: see [NotificationMessageBuilder.build]. */
    fun sendNotificationToUser(
        userId: Long,
        title: String,
        body: String,
        data: Map<String, String>? = null,
        imageUrl: String? = null,
        category: NotificationCategory = NotificationCategory.SYSTEM,
        expiry: Duration? = null,
    ): List<NotificationResponse> {
        val tokens = pushTokenService.getActiveTokensForUser(userId)
        
        if (tokens.isEmpty()) {
            logger.warn { "No active push tokens found for user: $userId" }
            return emptyList()
        }
        
        return notificationSender.sendToTokens(tokens, title, body, data, imageUrl, category, expiry)
    }
    
    /** Data-only push the app handles in the background; nothing is shown to the user. */
    fun sendSilentToUser(userId: Long, data: Map<String, String>): List<NotificationResponse> {
        val tokens = pushTokenService.getActiveTokensForUser(userId)
        if (tokens.isEmpty()) return emptyList()
        return notificationSender.sendSilentToTokens(tokens, data)
    }

    fun sendNotification(
        token: String,
        title: String,
        body: String,
        data: Map<String, String>? = null,
        imageUrl: String? = null,
        category: NotificationCategory = NotificationCategory.SYSTEM
    ): NotificationResponse {
        return notificationSender.send(token, title, body, data, imageUrl, category)
    }
}
