package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.shared.IdempotencyKeyReusedException
import com.alirezaiyan.vokab.server.shared.RequestInProgressException
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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

/** Real wallet, ledger and paid_requests table: what a learner pays when connections or servers die. */
@SpringBootTest
@ActiveProfiles("test")
class PaidRequestsTest {

    data class Answer(val words: List<String>)

    @Autowired lateinit var paidRequests: PaidRequests
    @Autowired lateinit var charger: CreditCharger
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var repair: CreditHoldRepair
    @Autowired lateinit var testUserHelper: TestUserHelper
    @Autowired lateinit var jdbc: JdbcTemplate

    private var userId = 0L
    private var full = 0
    private val runs = AtomicInteger()

    @BeforeEach
    fun setUp() {
        userId = testUserHelper.saveAndCommit(User(email = EMAIL, name = "Rita Retry")).requireId()
        full = balance()
        runs.set(0)
    }

    @AfterEach
    fun tearDown() {
        listOf("paid_requests", "credit_holds", "credit_transactions", "credit_wallets").forEach {
            jdbc.update("DELETE FROM $it WHERE user_id = ?", userId)
        }
        testUserHelper.deleteByEmail(EMAIL)
    }

    private fun balance() = credits.balance(userId).balance

    private fun holds() =
        jdbc.queryForObject("SELECT COUNT(*) FROM credit_holds WHERE user_id = ?", Int::class.java, userId)

    private fun ask(key: String?, request: String = "photo", work: () -> Answer = { Answer(listOf("Hund")) }): Answer =
        paidRequests.once(PaidCall(userId, key, "extract-words"), request) {
            charger.charge(userId, CreditAction.TEXT_TRANSLATION) {
                runs.incrementAndGet()
                work()
            }
        }

    @Test
    fun `a retry gets the same answer for one charge`() {
        val first = ask("k-1") { Answer(listOf("Hund", "Katze")) }
        val again = ask("k-1") { error("must not run") }

        assertEquals(first, again)
        assertEquals(1, runs.get())
        assertEquals(full - COST, balance())
    }

    @Test
    fun `without a key every call runs and pays`() {
        ask(null)
        ask(null)

        assertEquals(2, runs.get())
        assertEquals(full - 2 * COST, balance())
    }

    @Test
    fun `a failed request is refunded and may run again under its key`() {
        assertThrows<UpstreamServiceException> { ask("k-1") { throw UpstreamServiceException("down") } }
        assertEquals(full, balance())

        assertEquals(Answer(listOf("Hund")), ask("k-1"))
        assertEquals(full - COST, balance())
    }

    @Test
    fun `a key can't be reused for another request`() {
        ask("k-1", request = "photo")

        assertThrows<IdempotencyKeyReusedException> { ask("k-1", request = "other photo") }
        assertEquals(full - COST, balance())
    }

    @Test
    fun `an overlong key is refused before anything runs`() {
        assertThrows<IllegalArgumentException> { ask("k".repeat(65)) }
        assertEquals(0, runs.get())
    }

    @Test
    fun `simultaneous calls with one key run and pay once`() {
        val results = Executors.newFixedThreadPool(CALLS).use { pool ->
            val go = CountDownLatch(1)
            val futures = List(CALLS) {
                pool.submit(Callable {
                    go.await()
                    runCatching {
                        ask("k-1") {
                            Thread.sleep(300)
                            Answer(listOf("Hund"))
                        }
                    }
                })
            }
            go.countDown()
            futures.map { it.get() }
        }

        assertEquals(1, runs.get())
        assertEquals(full - COST, balance())
        assertTrue(results.any { it.isSuccess })
        assertTrue(results.filter { it.isFailure }.all { it.exceptionOrNull() is RequestInProgressException })
    }

    @Test
    fun `a request whose server died may run again after its time`() {
        // What a dead server leaves behind: a running request and a spend on hold
        credits.spend(userId, CreditAction.TEXT_TRANSLATION)
        jdbc.update(
            "INSERT INTO paid_requests (user_id, request_key, fingerprint, busy_until, created_at) " +
                "SELECT ?, 'k-dead', fingerprint, TIMESTAMP '2020-01-01 00:00:00', created_at FROM paid_requests " +
                "WHERE user_id = ? AND request_key = 'k-1'",
            userId.also { ask("k-1") }, userId,
        )
        jdbc.update("UPDATE credit_holds SET expires_at = TIMESTAMP '2020-01-01 00:00:00' WHERE user_id = ?", userId)

        ask("k-dead")
        repair.refundExpired()

        assertEquals(2, runs.get())
        assertEquals(full - 2 * COST, balance())
        assertEquals(0, holds())
    }

    @Test
    fun `an unfinished spend is refunded once, a finished or running one is not`() {
        ask(null)
        credits.spend(userId, CreditAction.TEXT_TRANSLATION)
        repair.refundExpired()
        assertEquals(full - 2 * COST, balance(), "still running")

        jdbc.update("UPDATE credit_holds SET expires_at = TIMESTAMP '2020-01-01 00:00:00' WHERE user_id = ?", userId)
        repair.refundExpired()
        repair.refundExpired()

        assertEquals(full - COST, balance())
        assertEquals(0, holds())
    }

    @Test
    fun `answers are deleted after a day`() {
        ask("k-1")
        ask("k-2")
        jdbc.update(
            "UPDATE paid_requests SET created_at = TIMESTAMP '2020-01-01 00:00:00' WHERE user_id = ? AND request_key = 'k-1'",
            userId,
        )

        paidRequests.deleteOld()

        val left = jdbc.queryForList("SELECT request_key FROM paid_requests WHERE user_id = ?", String::class.java, userId)
        assertEquals(listOf("k-2"), left)
    }

    private companion object {
        const val EMAIL = "rita-retry@gmail.com"
        const val COST = 1
        const val CALLS = 8
    }
}
