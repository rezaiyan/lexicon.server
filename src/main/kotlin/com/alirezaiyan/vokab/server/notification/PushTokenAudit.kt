package com.alirezaiyan.vokab.server.notification

import com.google.firebase.messaging.MessagingErrorCode
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/** What FCM says about the active push tokens. */
data class PushTokenAuditDto(
    val checked: Int,
    /** Platform → "OK" or the rejection → tokens. */
    val results: Map<String, Map<String, Int>>,
    val accountsBefore: Int,
    /** Accounts with at least one token that isn't dead. */
    val accountsAfter: Int,
    /** Tokens of uninstalled apps, switched off only when asked to. */
    val dead: Int,
    val deactivated: Int,
)

/** Finds tokens of uninstalled apps with a dry run, so nobody gets a push from it. */
@Service
class PushTokenAudit(
    private val pushTokenRepository: PushTokenRepository,
    private val pushTokenService: PushTokenService,
    private val notificationSender: NotificationSender,
) {
    /** Deliberately not transactional: the check is Firebase I/O. */
    fun run(deactivate: Boolean): PushTokenAuditDto {
        val tokens = pushTokenRepository.findActiveTokens()
        val checked = tokens.zip(notificationSender.checkTokens(tokens.map { it.token }))
        val (dead, alive) = checked.partition { (_, rejection) -> rejection?.code == MessagingErrorCode.UNREGISTERED }

        if (deactivate) dead.forEach { (token, _) -> pushTokenService.deactivateInvalidToken(token.token) }

        return PushTokenAuditDto(
            checked = checked.size,
            results = checked.groupBy({ it.first.platform }, { it.second }).mapValues { (_, rejections) ->
                rejections.groupingBy { if (it == null) "OK" else it.code?.name ?: "OTHER" }.eachCount()
            },
            accountsBefore = checked.distinctBy { it.first.userId }.size,
            accountsAfter = alive.distinctBy { it.first.userId }.size,
            dead = dead.size,
            deactivated = if (deactivate) dead.size else 0,
        ).also { logger.info { "Push token audit: $it" } }
    }
}
