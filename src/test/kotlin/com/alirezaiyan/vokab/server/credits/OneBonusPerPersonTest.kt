package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.auth.AccountDeletionService
import com.alirezaiyan.vokab.server.conversation.ConversationService
import com.alirezaiyan.vokab.server.invites.InviteProperties
import com.alirezaiyan.vokab.server.invites.InviteService
import com.alirezaiyan.vokab.server.subscription.RevenueCatClient
import com.alirezaiyan.vokab.server.subscription.RevenueCatEvent
import com.alirezaiyan.vokab.server.subscription.RevenueCatWebhookEvent
import com.alirezaiyan.vokab.server.subscription.StoreEntitlementState
import com.alirezaiyan.vokab.server.subscription.SubscriptionService
import com.alirezaiyan.vokab.server.user.SubscriptionStatus
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What someone gets again after deleting their account, or after moving a subscription: only what is left. */
@SpringBootTest
@ActiveProfiles("test")
class OneBonusPerPersonTest {

    @Autowired lateinit var helper: TestUserHelper
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var deletion: AccountDeletionService
    @Autowired lateinit var conversations: ConversationService
    @Autowired lateinit var invites: InviteService
    @Autowired lateinit var inviteProperties: InviteProperties
    @Autowired lateinit var subscriptions: SubscriptionService
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var revenueCat: RevenueCatClient

    private val created = mutableListOf<Long>()

    @BeforeEach
    fun invitesOn() {
        inviteProperties.credits = 10
        inviteProperties.maxRewarded = 2
    }

    @AfterEach
    fun cleanUp() {
        inviteProperties.credits = 0
        inviteProperties.maxRewarded = 10
        created.forEach { runCatching { deletion.deleteAccount(it) } }
    }

    // ── Deleting an account and coming back ──────────────────────────────────────────────────

    @Test
    fun `someone who comes back gets no second signup bonus and only what is left of the month`() {
        val name = unique()
        val first = join(name)
        credits.spend(first, CreditAction.PHOTO_EXTRACTION) // 3 of the 5 free ones
        val periodEnd = credits.balance(first).periodEndsAt

        deletion.deleteAccount(first)
        val balance = credits.balance(join(name))

        assertEquals(0, balance.bonusBalance)
        assertEquals(2, balance.allowanceRemaining)
        assertEquals(periodEnd, balance.periodEndsAt)
    }

    @Test
    fun `coming back twice changes nothing`() {
        val name = unique()
        val first = join(name)
        credits.spend(first, CreditAction.PHOTO_EXTRACTION)
        deletion.deleteAccount(first)
        val second = join(name)
        credits.spend(second, CreditAction.TEXT_TRANSLATION)
        deletion.deleteAccount(second)

        assertEquals(1, credits.balance(join(name)).balance)
    }

    @Test
    fun `an upgrade after coming back is reduced by what was used before`() {
        val name = unique()
        val first = join(name, premium = true)
        repeat(10) { credits.spend(first, CreditAction.CONVERSATION_BLOCK) } // 150 of 300
        deletion.deleteAccount(first)

        val second = join(name)
        assertEquals(0, credits.balance(second).allowanceRemaining)
        makePremium(second)

        assertEquals(150, credits.balance(second).allowanceRemaining)
    }

    @Test
    fun `an Apple account is recognized by its Apple id even with another email`() {
        val appleId = "apple-${unique()}"
        val first = join(unique(), appleId = appleId)
        credits.balance(first)
        deletion.deleteAccount(first)

        assertEquals(0, credits.balance(join(unique(), appleId = appleId)).bonusBalance)
    }

    @Test
    fun `the free conversation is not free again`() {
        val name = unique()
        val first = join(name)
        assertTrue(conversations.isFirstConversation(first))
        credits.balance(first)
        jdbc.update(
            "INSERT INTO conversation_sessions (user_id, client_session_id, language, native_language, level, scenario, " +
                "opt_corrections, opt_due_words, opt_recap, focus_words, opening, status, turns_paid, started_at, last_turn_at) " +
                "VALUES (?, 's', 'de', 'en', 'a1', 'free', true, true, true, '[]', 'Hallo', 'ENDED', 20, now(), now())",
            first,
        )
        deletion.deleteAccount(first)

        assertFalse(conversations.isFirstConversation(join(name)))
    }

    @Test
    fun `a new person still gets everything`() {
        val balance = credits.balance(join(unique()))

        assertEquals(15, balance.bonusBalance)
        assertEquals(5, balance.allowanceRemaining)
    }

    // ── Invites ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `friends who delete their account still count, and a returning friend earns nothing`() {
        val inviter = join(unique())
        val code = requireNotNull(invites.overview(inviter).url).substringAfterLast('/')
        val before = credits.balance(inviter).bonusBalance

        val names = List(3) { unique() }
        names.forEach { name ->
            val friend = join(name, reviewed = true)
            assertTrue(invites.accept(friend, code))
            credits.balance(friend)
            deletion.deleteAccount(friend)
        }

        assertEquals(before + 2 * 10, credits.balance(inviter).bonusBalance, "the limit is 2 friends")
        assertEquals(0, invites.overview(inviter).remaining)
        assertFalse(invites.accept(join(names.first(), reviewed = true), code))
    }

    // ── A subscription that moves to another account ─────────────────────────────────────────

    @Test
    fun `a subscription restored on another account brings what is left, back and forth`() {
        val a = join(unique(), premium = true)
        val b = join(unique())
        credits.balance(b)
        repeat(10) { credits.spend(a, CreditAction.CONVERSATION_BLOCK) } // 150 of 300
        val periodEnd = credits.balance(a).periodEndsAt

        transfer(from = a, to = b)
        await { credits.balance(b).allowanceRemaining == 150 }
        assertEquals(periodEnd, credits.balance(b).periodEndsAt)

        repeat(5) { credits.spend(b, CreditAction.CONVERSATION_BLOCK) } // 75 more
        transfer(from = b, to = a)
        await { credits.balance(a).allowanceRemaining == 75 }
    }

    private fun transfer(from: Long, to: Long) {
        val inactive = StoreEntitlementState.NONE.copy(hasPurchaseHistory = true)
        val active = inactive.copy(isActive = true, expiresAt = Instant.now().plus(Duration.ofDays(20)), willRenew = true)
        `when`(revenueCat.fetchEntitlementState("$from")).thenReturn(inactive)
        `when`(revenueCat.fetchEntitlementState("$to")).thenReturn(active)
        subscriptions.handleRevenueCatWebhook(
            RevenueCatWebhookEvent(
                api_version = "1.0",
                event = RevenueCatEvent(
                    id = UUID.randomUUID().toString(), type = "TRANSFER",
                    transferred_from = listOf("$from"), transferred_to = listOf("$to"),
                ),
            ),
        )
    }

    private fun join(name: String, premium: Boolean = false, reviewed: Boolean = false, appleId: String? = null): Long =
        helper.saveAndCommit(
            User(
                email = "$name@one-bonus.test", name = name,
                // Firebase gives a returning person a new id
                googleId = if (appleId == null) UUID.randomUUID().toString() else null,
                appleId = appleId,
                firstReviewAt = Instant.now().takeIf { reviewed },
            ),
        ).requireId().also {
            created += it
            if (premium) makePremium(it)
        }

    private fun makePremium(userId: Long) {
        jdbc.update(
            "UPDATE users SET subscription_status = ?, subscription_expires_at = now() + interval '20 days' WHERE id = ?",
            SubscriptionStatus.ACTIVE.name, userId,
        )
    }

    private fun unique() = UUID.randomUUID().toString()

    /** The transfer is applied right after the webhook commits, on another thread. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Condition not met within 10 s" }
            Thread.sleep(20)
        }
    }
}
