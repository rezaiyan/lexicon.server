package com.alirezaiyan.vokab.server.notification

import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.MessagingErrorCode
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Duration

private val logger = KotlinLogging.logger {}

interface NotificationSender {
    fun send(
        token: String,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration? = null,
    ): NotificationResponse
    
    fun sendToTokens(
        tokens: List<PushToken>,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration? = null,
    ): List<NotificationResponse>

    /** See [NotificationMessageBuilder.buildSilent]. */
    fun sendSilentToTokens(tokens: List<PushToken>, data: Map<String, String>): List<NotificationResponse>

    /**
     * Asks FCM whether it would accept a push to each of [tokens]; nothing reaches a device.
     * One entry per token, in order: null when accepted, else why not.
     */
    fun checkTokens(tokens: List<String>): List<TokenRejection?>
}

/** [code] is null for failures without an FCM code, such as a lost connection. */
data class TokenRejection(val code: MessagingErrorCode?)

class FirebaseNotificationSender(
    private val messageBuilder: NotificationMessageBuilder,
    private val tokenInvalidationHandler: TokenInvalidationHandler
) : NotificationSender {
    
    override fun send(
        token: String,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration?,
    ): NotificationResponse {
        return try {
            val message = messageBuilder.build(token, title, body, data, imageUrl, category, expiry)
            val messageId = FirebaseMessaging.getInstance().send(message)
            
            logger.info { "Notification sent successfully. Message ID: $messageId" }
            
            NotificationResponse(
                success = true,
                messageId = messageId
            )
        } catch (e: Exception) {
            logger.error(e) { "Failed to send notification" }
            
            tokenInvalidationHandler.handleInvalidToken(e, token)
            
            NotificationResponse(
                success = false,
                error = e.message
            )
        }
    }
    
    override fun sendToTokens(
        tokens: List<PushToken>,
        title: String,
        body: String,
        data: Map<String, String>?,
        imageUrl: String?,
        category: NotificationCategory,
        expiry: Duration?,
    ): List<NotificationResponse> {
        return tokens.map { pushToken ->
            send(pushToken.token, title, body, data, imageUrl, category, expiry)
        }
    }

    override fun sendSilentToTokens(tokens: List<PushToken>, data: Map<String, String>): List<NotificationResponse> =
        tokens.map { pushToken -> deliver(pushToken.token) { messageBuilder.buildSilent(pushToken.token, data) } }

    override fun checkTokens(tokens: List<String>): List<TokenRejection?> =
        tokens.chunked(MAX_BATCH).flatMap { batch ->
            val messages = batch.map { messageBuilder.buildSilent(it, mapOf("type" to "token_check")) }
            FirebaseMessaging.getInstance().sendEach(messages, true).responses
                .map { response ->
                    if (response.isSuccessful) null else TokenRejection(response.exception?.messagingErrorCode)
                }
        }

    private fun deliver(token: String, message: () -> Message): NotificationResponse =
        try {
            val messageId = FirebaseMessaging.getInstance().send(message())
            logger.info { "Silent push sent. Message ID: $messageId" }
            NotificationResponse(success = true, messageId = messageId)
        } catch (e: Exception) {
            logger.error(e) { "Failed to send silent push" }
            tokenInvalidationHandler.handleInvalidToken(e, token)
            NotificationResponse(success = false, error = e.message)
        }

    private companion object {
        /** FCM's limit for one batch. */
        const val MAX_BATCH = 500
    }
}

interface TokenInvalidationHandler {
    fun handleInvalidToken(exception: Exception, token: String)
}

class FirebaseTokenInvalidationHandler(
    private val pushTokenService: PushTokenService
) : TokenInvalidationHandler {
    
    override fun handleInvalidToken(exception: Exception, token: String) {
        // INVALID_ARGUMENT can also mean a bad payload, so only UNREGISTERED proves the token is dead
        if ((exception as? FirebaseMessagingException)?.messagingErrorCode == MessagingErrorCode.UNREGISTERED) {
            pushTokenService.deactivateInvalidToken(token)
        }
    }
}
