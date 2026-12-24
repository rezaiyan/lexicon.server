package com.alirezaiyan.vokab.server.credits

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Pays for a piece of work with credits: spend first (so concurrent requests can't overdraw),
 * run the work outside any transaction (AI calls take seconds; the wallet lock must not), and
 * refund when the work fails or [refundIf] says the user got nothing. Until then the spend is on
 * hold, so credits also come back when the server dies in between (see [CreditHoldRepair]).
 */
@Component
class CreditCharger(private val creditService: CreditService) {

    fun <T> charge(
        userId: Long,
        action: CreditAction,
        refundIf: (T) -> Boolean = { false },
        work: (CreditSpend?) -> T,
    ): T {
        val spend = creditService.spend(userId, action)
        val result = runCatching { work(spend) }
            .onFailure { refundQuietly(spend) }
            .getOrThrow()
        if (refundIf(result)) refundQuietly(spend) else settleQuietly(spend)
        return result
    }

    /** Gives back a spend that was settled, e.g. for something bought and never used. Joins the caller's transaction. */
    fun refund(userId: Long, spendId: Long) = creditService.refund(userId, spendId)

    /** Fails fast with `InsufficientCreditsException` when [action] is unaffordable; spends nothing. */
    fun requireAffordable(userId: Long, action: CreditAction) = creditService.requireAffordable(userId, action)

    /** The answer is there, whatever happens here; a hold that stays is refunded later, in the user's favour. */
    private fun settleQuietly(spend: CreditSpend?) {
        if (spend == null) return
        runCatching { creditService.settle(spend) }
            .onFailure { logger.error(it) { "Settling spend ${spend.transactionId} failed" } }
    }

    /** A failed refund must not mask the work's own outcome; [CreditHoldRepair] tries it again. */
    private fun refundQuietly(spend: CreditSpend?) {
        if (spend == null) return
        runCatching { creditService.refund(spend.userId, spend.transactionId) }
            .onSuccess { logger.info { "Refunded ${spend.cost} credits to userId=${spend.userId}" } }
            .onFailure {
                logger.error(it) { "Refund of spend ${spend.transactionId} for userId=${spend.userId} failed" }
            }
    }
}
