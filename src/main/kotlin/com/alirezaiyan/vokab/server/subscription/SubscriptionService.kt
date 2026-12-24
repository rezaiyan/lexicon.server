package com.alirezaiyan.vokab.server.subscription

import com.alirezaiyan.vokab.server.user.SubscriptionStatus
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import com.alirezaiyan.vokab.server.user.requireId
import com.alirezaiyan.vokab.server.shared.DomainEventPublisher

private val logger = KotlinLogging.logger {}

@Service
class SubscriptionService(
    private val subscriptionRepository: SubscriptionRepository,
    private val userRepository: UserRepository,
    private val domainEventPublisher: DomainEventPublisher,
    private val processedWebhookEventRepository: ProcessedWebhookEventRepository,
    private val revenueCatClient: RevenueCatClient,
    private val clock: Clock,
    private val revenueCatPolicy: RevenueCatPolicyProperties = RevenueCatPolicyProperties(),
) {

    /**
     * Applies a RevenueCat webhook to our user/subscription state.
     *
     * The mobile client calls `Purchases.logIn(user.id)`, so `app_user_id` is our numeric user id.
     * Events for unknown or anonymous customers are acknowledged and ignored — creating placeholder
     * users would grant premium to an account nobody can sign in to.
     * Each event id is applied once (RevenueCat redelivers until it gets a 2xx).
     */
    @Transactional
    fun handleRevenueCatWebhook(webhook: RevenueCatWebhookEvent) {
        val event = webhook.event
        logger.info { "Processing RevenueCat webhook: type=${event.type}, env=${event.environment}" }

        if (event.type == "TEST") return
        if (event.isSandbox && !revenueCatPolicy.allowSandbox) {
            // Acknowledged (2xx) so RevenueCat stops retrying, but a test-store purchase grants nothing
            logger.warn { "Ignoring SANDBOX RevenueCat event type=${event.type} (app.revenuecat.allow-sandbox is off)" }
            return
        }
        if (processedWebhookEventRepository.existsById(event.id)) {
            logger.info { "Skipping already processed RevenueCat event ${event.id}" }
            return
        }

        if (event.type == "TRANSFER") {
            handleTransfer(event)
            processedWebhookEventRepository.save(ProcessedWebhookEvent(eventId = event.id, eventType = event.type))
            return
        }

        val user = resolveUser(event)
        if (user == null) {
            logger.warn { "RevenueCat webhook for unknown user ids=${event.candidateUserIds}, type=${event.type}" }
        } else {
            applyEvent(user, event)
        }
        processedWebhookEventRepository.save(ProcessedWebhookEvent(eventId = event.id, eventType = event.type))
    }

    private fun applyEvent(user: User, event: RevenueCatEvent) {
        when (event.type) {
            "INITIAL_PURCHASE" -> activate(user, event, autoRenew = true, Activation.INITIAL_PURCHASE)
            "RENEWAL" -> activate(user, event, autoRenew = true, Activation.RENEWAL)
            "UNCANCELLATION" -> activate(user, event, autoRenew = true, Activation.UNCANCELLATION)
            "NON_RENEWING_PURCHASE" -> activate(user, event, autoRenew = false, Activation.NON_RENEWING_PURCHASE)
            "CANCELLATION" -> handleCancellation(user, event)
            "EXPIRATION" -> handleExpiration(user, event)
            "BILLING_ISSUE" -> handleBillingIssue(user, event)
            "SUBSCRIPTION_PAUSED" -> handlePause(user, event)
            // Entitlement is unchanged by these; RevenueCat follows up with the events above when it is.
            "PRODUCT_CHANGE", "SUBSCRIBER_ALIAS" ->
                logger.info { "RevenueCat ${event.type} for userId=${user.id}, no state change" }
            else -> logger.warn { "Unknown webhook event type: ${event.type}" }
        }
    }

    // ── Store sync (reconciliation path that doesn't depend on webhooks) ─────────────────────

    /**
     * Pulls the customer's entitlements from RevenueCat and makes our user state match.
     * Network/config failures never downgrade — the current state is kept. Premium grants live in
     * separate columns and are unaffected.
     */
    fun syncFromRevenueCat(userId: Long): SyncOutcome {
        val user = userRepository.findById(userId).orElse(null) ?: return SyncOutcome.UNKNOWN_USER
        val appUserId = user.revenueCatUserId ?: user.id.toString()
        val state = revenueCatClient.fetchEntitlementState(appUserId) ?: return SyncOutcome.UNAVAILABLE

        if (state.hasPurchaseHistory && user.revenueCatUserId == null) {
            userRepository.linkRevenueCatUserId(userId, appUserId, Instant.now(clock))
        }

        val statusUpdated = syncStatus(user, state)
        val issuesUpdated = syncIssues(user, state)
        return if (statusUpdated || issuesUpdated) SyncOutcome.UPDATED else SyncOutcome.UNCHANGED
    }

    private fun syncStatus(user: User, state: StoreEntitlementState): Boolean {
        val target = targetState(user, state) ?: return false
        if (target.first == user.subscriptionStatus && target.second == user.subscriptionExpiresAt) return false

        userRepository.updateSubscription(user.requireId(), target.first, target.second, Instant.now(clock))
        logger.info {
            "RevenueCat sync updated userId=${user.id}: ${user.subscriptionStatus} -> ${target.first}, " +
                "expiresAt=${target.second}"
        }
        return true
    }

    /**
     * Keeps the billing-issue and pause markers in line with the store, so a missed BILLING_ISSUE
     * (or the renewal that fixed it) and a cancel that voided a scheduled pause are still
     * reflected. The resume date itself only comes from SUBSCRIPTION_PAUSED: the API doesn't report it.
     */
    private fun syncIssues(user: User, state: StoreEntitlementState): Boolean {
        val billingIssueAt = if (state.isActive && state.hasBillingIssue) {
            user.subscriptionBillingIssueAt ?: Instant.now(clock)
        } else {
            null
        }
        val pauseResumesAt = user.subscriptionPauseResumesAt.takeUnless { state.isCanceled }
        if (billingIssueAt == user.subscriptionBillingIssueAt && pauseResumesAt == user.subscriptionPauseResumesAt) {
            return false
        }
        userRepository.updateSubscriptionIssues(user.requireId(), billingIssueAt, pauseResumesAt, Instant.now(clock))
        return true
    }

    /**
     * Status/expiry our DB should hold for this store state, or null to leave it alone.
     * Canceled is checked before trial: a canceled trial won't charge, which is what the app shows.
     */
    private fun targetState(user: User, state: StoreEntitlementState): Pair<SubscriptionStatus, Instant?>? = when {
        state.isActive -> {
            val status = when {
                !state.willRenew && state.expiresAt != null -> SubscriptionStatus.CANCELLED
                state.isTrial -> SubscriptionStatus.TRIAL
                else -> SubscriptionStatus.ACTIVE
            }
            status to state.expiresAt
        }
        user.subscriptionStatus in STORE_DERIVED_STATUSES -> SubscriptionStatus.EXPIRED to null
        else -> null
    }

    /** Re-syncs every user in [scope]; see [ReconcileScope]. */
    fun reconcile(scope: ReconcileScope): ReconcileReport = reconcile(
        when (scope) {
            ReconcileScope.LINKED -> userRepository.findIdsLinkedToRevenueCat()
            ReconcileScope.ALL -> userRepository.findActiveUserIds()
        }
    )

    /**
     * Re-syncs the given users against RevenueCat, then expires lapsed statuses.
     * Used by the nightly job and the admin backfill.
     */
    fun reconcile(userIds: List<Long>, pause: Duration = Duration.ofMillis(200)): ReconcileReport {
        val outcomes = mutableMapOf<SyncOutcome, Int>()
        if (revenueCatClient.isConfigured) {
            userIds.forEach { id ->
                val outcome = syncFromRevenueCat(id)
                outcomes.merge(outcome, 1, Int::plus)
                if (!pause.isZero) Thread.sleep(pause.toMillis())
            }
        } else {
            logger.warn { "RevenueCat API key not configured; skipping store sync for ${userIds.size} users" }
        }
        val expired = expireLapsedSubscriptions()
        return ReconcileReport(checked = userIds.size, outcomes = outcomes, expired = expired)
    }

    fun expireLapsedSubscriptions(): Int =
        userRepository.expireLapsedSubscriptions(Instant.now(clock), STORE_DERIVED_STATUSES, SubscriptionStatus.EXPIRED)

    // ── Webhook handlers ─────────────────────────────────────────────────────────────────────

    /**
     * Finds the user by a previously linked RevenueCat id, or by our numeric user id
     * (which the client uses as the RevenueCat app user id) and links it on first sight.
     */
    private fun resolveUser(event: RevenueCatEvent): User? =
        event.candidateUserIds.firstNotNullOfOrNull(::resolveCandidate)

    private fun resolveCandidate(candidate: String): User? {
        userRepository.findByRevenueCatUserId(candidate).orElse(null)?.let { return it }

        val user = candidate.toLongOrNull()
            ?.let { userRepository.findById(it).orElse(null) }
            ?: return null

        if (user.revenueCatUserId == null) {
            logger.info { "Linking RevenueCat id to userId=${user.id}" }
            userRepository.linkRevenueCatUserId(user.requireId(), candidate, Instant.now(clock))
            user.mirrorRevenueCatUserId(candidate)
        }
        return user
    }

    /**
     * A restore on another account moved the entitlement. TRANSFER carries no app_user_id, only
     * both sides, so re-sync every known user involved: the source loses premium, the target gains it.
     * Listeners then move what is left of the month's credits.
     */
    private fun handleTransfer(event: RevenueCatEvent) {
        val byId = event.transferUserIds.mapNotNull { id -> resolveCandidate(id)?.let { id to it } }.toMap()
        val users = byId.values.distinctBy { it.id }
        if (users.isEmpty()) {
            logger.warn { "RevenueCat TRANSFER with no known users, ids=${event.transferUserIds}" }
            return
        }
        users.forEach { user ->
            val outcome = syncFromRevenueCat(user.requireId())
            logger.info { "RevenueCat TRANSFER re-synced userId=${user.id}: $outcome" }
        }
        val from = event.transferred_from.orEmpty().mapNotNull { byId[it]?.id }.distinct()
        val to = event.transferred_to.orEmpty().mapNotNull { byId[it]?.id }.distinct() - from.toSet()
        if (from.isNotEmpty() && to.isNotEmpty()) {
            domainEventPublisher.publish(SubscriptionTransferred(from, to, Instant.now(clock)))
        }
    }

    /**
     * Renewal payment failed. RevenueCat keeps the entitlement through the store's grace period,
     * so access continues until the grace period ends (not the paid period's end, or the nightly
     * expiry would revoke it early), and the user should fix their payment method before then.
     * Listeners (the push) run after commit, so a rolled-back (and later redelivered) event can't
     * notify twice.
     */
    private fun handleBillingIssue(user: User, event: RevenueCatEvent) {
        val now = Instant.now(clock)
        val graceEnd = event.gracePeriodExpirationAtMs?.let { Instant.ofEpochMilli(it) }
        if (graceEnd != null && user.hasStoreAccessEndingBefore(graceEnd)) {
            updateUserSubscriptionStatus(user, user.subscriptionStatus, graceEnd)
        }
        userRepository.updateSubscriptionIssues(user.requireId(), now, user.subscriptionPauseResumesAt, now)
        domainEventPublisher.publish(SubscriptionBillingIssue(user.requireId(), event.product_id, now))
        logger.info { "Billing issue for userId=${user.id}, grace period until $graceEnd" }
    }

    /**
     * Google Play pause. Sent when the user schedules it: access continues until the paid period
     * ends, then EXPIRATION (reason SUBSCRIPTION_PAUSED) follows. Either way the app shows when
     * the subscription resumes, so that date is kept until it renews.
     */
    private fun handlePause(user: User, event: RevenueCatEvent) {
        val resumesAt = event.autoResumeAtMs?.let { Instant.ofEpochMilli(it) }
        val now = Instant.now(clock)
        userRepository.updateSubscriptionIssues(user.requireId(), user.subscriptionBillingIssueAt, resumesAt, now)
        domainEventPublisher.publish(SubscriptionPaused(user.requireId(), event.product_id, resumesAt, now))
        logger.info { "Subscription pause for userId=${user.id}, resumes at $resumesAt" }
    }

    private fun activate(user: User, event: RevenueCatEvent, autoRenew: Boolean, activation: Activation) {
        val expiresAt = event.expiresAt()
        val productId = event.product_id

        if (productId != null) {
            val now = Instant.now(clock)
            val subscription = findSubscription(event)
                ?: Subscription(
                    user = user,
                    revenueCatSubscriptionId = event.subscriptionKey,
                    productId = productId,
                    status = SubscriptionStatus.ACTIVE,
                    startedAt = event.purchased_at_ms?.let { Instant.ofEpochMilli(it) } ?: now,
                )
            subscription.also {
                it.productId = productId
                it.status = SubscriptionStatus.ACTIVE
                it.expiresAt = expiresAt
                it.cancelledAt = null
                it.isTrial = event.isTrial
                it.autoRenew = autoRenew
                it.updatedAt = now
            }
            subscriptionRepository.save(subscription)
        } else {
            logger.warn { "RevenueCat ${event.type} without product_id for userId=${user.id}" }
        }

        val status = if (event.isTrial) SubscriptionStatus.TRIAL else SubscriptionStatus.ACTIVE
        updateUserSubscriptionStatus(user, status, expiresAt)
        // A successful charge (or resumed pause) ends both
        userRepository.updateSubscriptionIssues(user.requireId(), null, null, Instant.now(clock))

        domainEventPublisher.publish(
            SubscriptionActivated(user.requireId(), productId, event.isTrial, activation, Instant.now(clock))
        )
        logger.info { "RevenueCat ${event.type} applied for userId=${user.id}, status=$status, expiresAt=$expiresAt" }
    }

    /**
     * CANCELLATION means auto-renew was turned off (or a refund happened). The user keeps
     * premium until [RevenueCatEvent.expiration_at_ms]; [FeatureAccessService] honours that.
     */
    private fun handleCancellation(user: User, event: RevenueCatEvent) {
        val now = Instant.now(clock)
        val expiresAt = event.expiresAt()

        findSubscription(event)?.let { subscription ->
            subscription.status = SubscriptionStatus.CANCELLED
            subscription.cancelledAt = now
            subscription.autoRenew = false
            if (expiresAt != null) subscription.expiresAt = expiresAt
            subscription.updatedAt = now
            subscriptionRepository.save(subscription)
        }

        val status = if (expiresAt != null && expiresAt.isAfter(now)) {
            SubscriptionStatus.CANCELLED
        } else {
            SubscriptionStatus.EXPIRED
        }
        updateUserSubscriptionStatus(user, status, expiresAt)
        // Canceling voids a scheduled pause: the subscription ends instead of resuming
        if (user.subscriptionPauseResumesAt != null) {
            userRepository.updateSubscriptionIssues(user.requireId(), user.subscriptionBillingIssueAt, null, now)
        }
        domainEventPublisher.publish(
            SubscriptionCancelled(user.requireId(), event.product_id, event.cancel_reason, now)
        )

        logger.info { "Subscription cancelled for userId=${user.id}, access until $expiresAt" }
    }

    private fun handleExpiration(user: User, event: RevenueCatEvent) {
        findSubscription(event)?.let { subscription ->
            subscription.status = SubscriptionStatus.EXPIRED
            subscription.updatedAt = Instant.now(clock)
            subscriptionRepository.save(subscription)
        }

        // Events can arrive out of order; don't let an old subscription's expiry revoke a newer one.
        val eventExpiry = event.expiresAt()
        val userExpiry = user.subscriptionExpiresAt
        if (eventExpiry != null && userExpiry != null && userExpiry.isAfter(eventExpiry)) {
            logger.info { "Ignoring stale EXPIRATION for userId=${user.id}: access runs until $userExpiry" }
            return
        }

        updateUserSubscriptionStatus(user, SubscriptionStatus.EXPIRED, null)
        // A pause taking effect expires access but keeps the resume date the app shows; any other
        // expiry ends the subscription, and with it a pending pause or payment problem.
        val pauseResumesAt = user.subscriptionPauseResumesAt
            .takeIf { event.expirationReason == EXPIRATION_REASON_PAUSED }
        userRepository.updateSubscriptionIssues(user.requireId(), null, pauseResumesAt, Instant.now(clock))
        domainEventPublisher.publish(SubscriptionExpired(user.requireId(), event.product_id, Instant.now(clock)))

        logger.info { "Subscription expired for userId=${user.id}" }
    }

    /** Store access (not an expired or free status) that ends before [instant]. */
    private fun User.hasStoreAccessEndingBefore(instant: Instant): Boolean =
        subscriptionStatus in STORE_DERIVED_STATUSES && subscriptionExpiresAt?.isBefore(instant) == true

    private fun findSubscription(event: RevenueCatEvent): Subscription? =
        subscriptionRepository.findByRevenueCatSubscriptionId(event.subscriptionKey).orElse(null)

    private fun updateUserSubscriptionStatus(user: User, status: SubscriptionStatus, expiresAt: Instant?) {
        userRepository.updateSubscription(user.requireId(), status, expiresAt, Instant.now(clock))
    }

    private fun RevenueCatEvent.expiresAt(): Instant? = expiration_at_ms?.let { Instant.ofEpochMilli(it) }

    companion object {
        private const val EXPIRATION_REASON_PAUSED = "SUBSCRIPTION_PAUSED"

        /** Statuses that come from the store (and so may be lapsed/expired by it). */
        val STORE_DERIVED_STATUSES = listOf(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIAL, SubscriptionStatus.CANCELLED)
    }
}

enum class ReconcileScope {
    /** Users already linked to RevenueCat — the nightly job. */
    LINKED,

    /** Every active user; recovers purchases whose webhooks never arrived. */
    ALL,
}

enum class SyncOutcome { UPDATED, UNCHANGED, UNAVAILABLE, UNKNOWN_USER }

data class ReconcileReport(
    val checked: Int,
    val outcomes: Map<SyncOutcome, Int>,
    val expired: Int,
)
