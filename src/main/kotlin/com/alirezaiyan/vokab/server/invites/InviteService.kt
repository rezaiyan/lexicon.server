package com.alirezaiyan.vokab.server.invites

import com.alirezaiyan.vokab.server.analytics.FirstReviewRecorded
import com.alirezaiyan.vokab.server.credits.CreditService
import com.alirezaiyan.vokab.server.credits.CreditTransactionType
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.DomainEvent
import com.alirezaiyan.vokab.server.shared.DomainEventPublisher
import com.alirezaiyan.vokab.server.shared.randomToken
import com.alirezaiyan.vokab.server.user.BenefitClaims
import com.alirezaiyan.vokab.server.user.UserRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** A friend did their first review: [inviterId] and the friend each got [credits]. */
data class InviteRewarded(
    val inviterId: Long,
    val credits: Int,
    override val occurredAt: Instant,
) : DomainEvent

private const val CODE_BYTES = 6

/** Public page of an invite; the app opens the same address. */
const val INVITE_PATH = "/i"

/**
 * Invites: a new learner who joins through a friend's link and does a first review earns both of them AI
 * credits. Limits against made-up accounts: only new people (an account younger than [NEW_ACCOUNT], none
 * before it) can accept, once, never their own code, and one inviter is rewarded for at most
 * [InviteProperties.maxRewarded] friends.
 */
@Service
class InviteService(
    private val codes: InviteCodeRepository,
    private val invites: InviteRepository,
    private val userRepository: UserRepository,
    private val creditService: CreditService,
    private val benefitClaims: BenefitClaims,
    private val properties: InviteProperties,
    private val appProperties: AppProperties,
    private val eventPublisher: DomainEventPublisher,
    private val clock: Clock,
) {
    @Transactional
    fun overview(userId: Long): InviteOverviewDto {
        if (!properties.enabled) return InviteOverviewDto(enabled = false)
        val code = codes.findByUserId(userId)
            ?: codes.save(
                InviteCode(
                    userId = userId, code = randomToken(CODE_BYTES), createdAt = now(),
                    rewarded = benefitClaims.of(userId)?.invitesRewarded ?: 0,
                ),
            )
        return InviteOverviewDto(
            enabled = true,
            url = "${appProperties.links.baseUrl}$INVITE_PATH/${code.code}",
            credits = properties.credits,
            joined = maxOf(invites.countByInviterId(userId), code.rewarded),
            rewarded = code.rewarded,
            remaining = (properties.maxRewarded - code.rewarded).coerceAtLeast(0),
        )
    }

    /** The credits an invite is worth right now; null when [code] is unknown or invites are off. */
    @Transactional(readOnly = true)
    fun creditsFor(code: String): Int? =
        properties.credits.takeIf { properties.enabled && codes.findByCode(code) != null }

    /** Ties a new account to whoever invited it. False when the invite doesn't count for this account. */
    @Transactional
    fun accept(userId: Long, code: String): Boolean {
        val inviterId = codes.findByCode(code)?.userId
        val user = userRepository.findById(userId).orElse(null)
        val counts = properties.enabled && inviterId != null && inviterId != userId && user != null &&
            user.createdAt.isAfter(now().minus(NEW_ACCOUNT)) && !invites.existsByUserId(userId) &&
            benefitClaims.of(userId) == null
        if (!counts) return false
        invites.save(Invite(userId = userId, inviterId = inviterId, createdAt = now()))
        // Someone who tried Lexicon before signing in brings their first review along
        if (user.firstReviewAt != null) reward(userId)
        return true
    }

    /** Pays both sides once, after the friend's first review. */
    @Transactional
    fun reward(userId: Long) {
        val invite = invites.findByUserId(userId) ?: return
        if (!properties.enabled || codes.findForUpdate(invite.inviterId) == null) return
        if (invites.markRewarded(requireNotNull(invite.id), properties.maxRewarded, now()) == 0) return
        codes.countReward(invite.inviterId)
        // Always in the same order, so two rewards can't wait for each other's wallet
        listOf(invite.inviterId, userId).sorted().forEach {
            creditService.grantBonus(
                it, properties.credits, note = "invite ${invite.id}", type = CreditTransactionType.INVITE_BONUS,
            )
        }
        eventPublisher.publish(InviteRewarded(invite.inviterId, properties.credits, now()))
        logger.info { "Rewarded invite ${invite.id} with ${properties.credits} credits each" }
    }

    private fun now(): Instant = Instant.now(clock)

    private companion object {
        val NEW_ACCOUNT: Duration = Duration.ofDays(7)
    }
}

@Component
class InviteRewardListener(private val inviteService: InviteService) {
    @ApplicationModuleListener
    fun on(event: FirstReviewRecorded) = inviteService.reward(event.userId)
}

data class InviteOverviewDto(
    val enabled: Boolean,
    val url: String? = null,
    /** What each of the two gets. */
    val credits: Int = 0,
    /** Friends who joined, and those whose first review was rewarded. */
    val joined: Int = 0,
    val rewarded: Int = 0,
    /** Friends still worth credits to this learner. */
    val remaining: Int = 0,
)
