package com.alirezaiyan.vokab.server.notification

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration
class PushNotificationConfig {
    
    @Bean
    fun notificationMessageBuilder(clock: Clock): NotificationMessageBuilder {
        return FirebaseNotificationMessageBuilder(clock)
    }
    
    @Bean
    fun tokenInvalidationHandler(
        pushTokenService: PushTokenService
    ): TokenInvalidationHandler {
        return FirebaseTokenInvalidationHandler(pushTokenService)
    }
    
    @Bean
    fun notificationSender(
        messageBuilder: NotificationMessageBuilder,
        tokenInvalidationHandler: TokenInvalidationHandler
    ): NotificationSender {
        return FirebaseNotificationSender(messageBuilder, tokenInvalidationHandler)
    }
}
