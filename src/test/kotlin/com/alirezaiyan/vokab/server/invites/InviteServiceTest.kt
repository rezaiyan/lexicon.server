package com.alirezaiyan.vokab.server.invites

import com.alirezaiyan.vokab.server.credits.CreditService
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.DomainEvent
import com.alirezaiyan.vokab.server.shared.DomainEventPublisher
import com.alirezaiyan.vokab.server.user.BenefitClaims
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.UserRepository
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InviteServiceTest {

    @Autowired lateinit var codes: InviteCodeRepository
    @Autowired lateinit var invites: InviteRepository
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var claims: BenefitClaims
    @Autowired lateinit var clock: Clock

    private val properties = InviteProperties(credits = 10, maxRewarded = 2)
    private val published = mutableListOf<DomainEvent>()
    private val publisher = object : DomainEventPublisher {
        override fun publish(event: DomainEvent) {
            published += event
        }
    }
    private lateinit var service: InviteService
    private lateinit var inviter: User
    private lateinit var code: String

    @BeforeEach
    fun setUp() {
        service = InviteService(codes, invites, users, credits, claims, properties, AppProperties(), publisher, clock)
        inviter = user("inviter", age = Duration.ofDays(100))
        code = requireNotNull(service.overview(inviter.requireId()).url).substringAfterLast('/')
    }

    private fun user(name: String, age: Duration = Duration.ZERO, reviewed: Boolean = false) = users.save(
        User(
            email = "$name@invites.test", name = name, createdAt = Instant.now(clock).minus(age),
            firstReviewAt = Instant.now(clock).takeIf { reviewed },
        ),
    )

    private fun bonus(user: User) = credits.balance(user.requireId()).bonusBalance

    @Test
    fun `both get credits after the friend's first review, once`() {
        val friend = user("friend")
        val before = bonus(inviter)
        val friendBefore = bonus(friend)

        assertTrue(service.accept(friend.requireId(), code))
        assertEquals(before, bonus(inviter), "nothing before the review")

        service.reward(friend.requireId())
        service.reward(friend.requireId())

        assertEquals(before + 10, bonus(inviter))
        assertEquals(friendBefore + 10, bonus(friend))
        assertEquals(1, service.overview(inviter.requireId()).rewarded)
        assertEquals(
            listOf(inviter.requireId() to 10),
            published.filterIsInstance<InviteRewarded>().map { it.inviterId to it.credits },
            "the inviter is told once",
        )
    }

    @Test
    fun `a friend who reviewed before signing in is rewarded on accepting`() {
        val friend = user("early", reviewed = true)
        val before = bonus(friend)

        service.accept(friend.requireId(), code)

        assertEquals(before + 10, bonus(friend))
    }

    @Test
    fun `own codes, old accounts, unknown codes and second invites don't count`() {
        val old = user("old", age = Duration.ofDays(8))
        val friend = user("taken")
        assertTrue(service.accept(friend.requireId(), code))

        assertFalse(service.accept(inviter.requireId(), code))
        assertFalse(service.accept(old.requireId(), code))
        assertFalse(service.accept(user("lost").requireId(), "nope"))
        assertFalse(service.accept(friend.requireId(), code))
    }

    @Test
    fun `an inviter is rewarded for a limited number of friends`() {
        val before = bonus(inviter)

        repeat(3) { i -> service.accept(user("friend$i", reviewed = true).requireId(), code) }

        assertEquals(before + 2 * 10, bonus(inviter))
        val overview = service.overview(inviter.requireId())
        assertEquals(listOf(3, 2, 0), listOf(overview.joined, overview.rewarded, overview.remaining))
    }

    @Test
    fun `with no credits set invites are off`() {
        val off = InviteService(codes, invites, users, credits, claims, InviteProperties(), AppProperties(), publisher, clock)
        val friend = user("friend")

        assertFalse(off.overview(inviter.requireId()).enabled)
        assertFalse(off.accept(friend.requireId(), code))
        assertEquals(null, off.creditsFor(code))
    }
}
