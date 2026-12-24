package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.subscription.SubscriptionTransferred
import com.alirezaiyan.vokab.server.user.UserRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * A subscription has one allowance per month, whichever account holds it. When a restore moves it, the
 * new account takes over the running month: its reset date and what was already used.
 *
 * shortcut: moves the month between two existing accounts; key it by store subscription id if more is needed.
 */
@Component
class SubscriptionCreditTransfer(
    private val creditService: CreditService,
    private val walletRepository: CreditWalletRepository,
    private val transactionRepository: CreditTransactionRepository,
    private val userRepository: UserRepository,
    private val clock: Clock,
) {
    @ApplicationModuleListener
    fun on(event: SubscriptionTransferred) {
        val users = (event.fromUserIds + event.toUserIds).distinct().sorted().filter(userRepository::existsById)
        // Settles and locks each wallet, always in the same order, so two transfers can't wait for each other
        users.forEach { creditService.balance(it) }
        for (from in event.fromUserIds.filter { it in users }) {
            for (to in event.toUserIds.filter { it in users }) move(from, to)
        }
    }

    /** Applying it twice changes nothing: use that is already known is not added again. */
    private fun move(from: Long, to: Long) {
        val source = checkNotNull(walletRepository.findForUpdate(from))
        val target = checkNotNull(walletRepository.findForUpdate(to))
        val used = source.carriedUse + transactionRepository.allowanceUsedSince(from, source.periodStart)
        val ownUse = transactionRepository.allowanceUsedSince(to, source.periodStart)

        target.carriedUse = maxOf(target.carriedUse, used - ownUse)
        target.periodStart = source.periodStart
        target.periodEnd = source.periodEnd
        target.updatedAt = Instant.now(clock)
        val allowance = creditService.balance(to).monthlyAllowance
        val left = (allowance - ownUse - target.carriedUse).coerceAtLeast(0)
        val delta = (left - target.allowanceRemaining).coerceAtMost(0)
        if (delta != 0) {
            target.allowanceRemaining += delta
            transactionRepository.save(
                CreditTransaction(
                    userId = to, type = CreditTransactionType.ALLOWANCE_ADJUSTED, allowanceDelta = delta,
                    note = "subscription moved", createdAt = Instant.now(clock),
                ),
            )
        }
        logger.info { "Subscription moved from userId=$from to userId=$to: $used used this month, $delta allowance" }
    }
}
