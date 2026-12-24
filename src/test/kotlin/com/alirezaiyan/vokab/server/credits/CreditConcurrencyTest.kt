package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.shared.InsufficientCreditsException
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Different paid requests of one learner at the same moment, against the real wallet row and ledger. */
@SpringBootTest
@ActiveProfiles("test")
class CreditConcurrencyTest {

    @Autowired lateinit var charger: CreditCharger
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var properties: CreditProperties
    @Autowired lateinit var testUserHelper: TestUserHelper
    @Autowired lateinit var jdbc: JdbcTemplate

    private var userId = 0L
    private val runs = AtomicInteger()

    @BeforeEach
    fun setUp() {
        userId = testUserHelper.saveAndCommit(User(email = EMAIL, name = "Connie Current")).requireId()
        runs.set(0)
    }

    @AfterEach
    fun tearDown() {
        listOf("credit_holds", "credit_transactions", "credit_wallets").forEach {
            jdbc.update("DELETE FROM $it WHERE user_id = ?", userId)
        }
        testUserHelper.deleteByEmail(EMAIL)
    }

    @Test
    fun `simultaneous requests never spend more than the balance`() {
        val full = credits.balance(userId).balance
        val affordable = full / properties.costOf(PHOTO)
        assertTrue(affordable in 1 until CALLS, "the test needs more calls than the balance pays for")

        val results = allAtOnce { charger.charge(userId, PHOTO) { runs.incrementAndGet() } }

        assertEquals(affordable, results.count { it.isSuccess })
        assertEquals(affordable, runs.get(), "work must only run for calls that paid")
        assertTrue(results.filter { it.isFailure }.all { it.exceptionOrNull() is InsufficientCreditsException })
        assertEquals(full - affordable * properties.costOf(PHOTO), credits.balance(userId).balance)
        assertLedgerMatchesWallet()
    }

    @Test
    fun `simultaneous requests that fail give everything back`() {
        val full = credits.balance(userId).balance

        allAtOnce { charger.charge(userId, PHOTO) { throw UpstreamServiceException("provider down") } }

        assertEquals(full, credits.balance(userId).balance)
        assertLedgerMatchesWallet()
    }

    @Test
    fun `simultaneous first requests give one signup bonus`() {
        val balances = allAtOnce { credits.balance(userId).balance }.map { it.getOrThrow() }

        assertEquals(setOf(properties.signupBonus + properties.freeMonthlyAllowance), balances.toSet())
        assertEquals(1, count("credit_transactions WHERE type = 'SIGNUP_BONUS' AND user_id = ?"))
        assertLedgerMatchesWallet()
    }

    private fun assertLedgerMatchesWallet() {
        val ledger = jdbc.queryForObject(
            "SELECT SUM(allowance_delta + bonus_delta) FROM credit_transactions WHERE user_id = ?", Int::class.java, userId,
        )
        assertEquals(credits.balance(userId).balance, ledger)
        assertEquals(0, count("credit_holds WHERE user_id = ?"), "finished work must not stay on hold")
    }

    private fun count(from: String) = jdbc.queryForObject("SELECT COUNT(*) FROM $from", Int::class.java, userId)

    private fun <T> allAtOnce(call: () -> T): List<Result<T>> = Executors.newFixedThreadPool(CALLS).use { pool ->
        val go = CountDownLatch(1)
        val futures = List(CALLS) {
            pool.submit(Callable {
                go.await()
                runCatching(call)
            })
        }
        go.countDown()
        futures.map { it.get() }
    }

    private companion object {
        const val EMAIL = "simultaneous@credits.test"
        const val CALLS = 20
        val PHOTO = CreditAction.PHOTO_EXTRACTION
    }
}
