package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.ai.AiClient
import com.alirezaiyan.vokab.server.ai.AiOperation
import com.alirezaiyan.vokab.server.ai.ChatMessage
import com.alirezaiyan.vokab.server.credits.CreditService
import com.alirezaiyan.vokab.server.shared.ConversationBlockUsedUpException
import com.alirezaiyan.vokab.server.shared.InsufficientCreditsException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Answers slowly enough that requests sent together really overlap. */
class SlowConversationAi : AiClient {
    val calls = AtomicInteger()

    /** Never reset: a reply equal to the one before it makes the service ask again. */
    private val replies = AtomicInteger()

    @Volatile
    var failNext = false

    override fun chat(system: String, messages: List<ChatMessage>, operation: AiOperation): String? {
        calls.incrementAndGet()
        Thread.sleep(ANSWER_MILLIS)
        if (failNext) {
            failNext = false
            return null
        }
        return """{"reply": "Antwort ${replies.incrementAndGet()}", "correction": null}"""
    }

    override fun complete(prompt: String, operation: AiOperation): String? = error("not used")

    override fun completeWithImage(jpegBase64: String, prompt: String, operation: AiOperation): String? =
        error("not used")

    private companion object {
        const val ANSWER_MILLIS = 150L
    }
}

/** Requests of one learner sent at the same moment are handled one after another. */
@SpringBootTest
@ActiveProfiles("test")
@Import(ConversationConcurrencyTest.AiConfig::class)
class ConversationConcurrencyTest {

    @TestConfiguration
    class AiConfig {
        @Bean
        @Primary
        fun slowConversationAi() = SlowConversationAi()
    }

    @Autowired lateinit var service: ConversationService
    @Autowired lateinit var ai: SlowConversationAi
    @Autowired lateinit var testUserHelper: TestUserHelper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var credits: CreditService

    private var userId = 0L

    @BeforeEach
    fun setUp() {
        userId = testUserHelper.saveAndCommit(User(email = EMAIL, name = "Connie Current")).requireId()
        ai.calls.set(0)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM credit_transactions WHERE user_id = ?", userId)
        jdbc.update("DELETE FROM credit_wallets WHERE user_id = ?", userId)
        testUserHelper.deleteByEmail(EMAIL)
    }

    @Test
    fun `only one of many simultaneous first conversations is free`() {
        val before = balance()

        val results = together { service.start(userId, startRequest("s-$it")) }

        // One free, two paid from the 20 credits of a new account, the rest refused before any model call
        assertEquals(3, results.count { it.isSuccess })
        assertEquals(7, results.count { it.exceptionOrNull() is InsufficientCreditsException })
        assertEquals(before - 2 * BLOCK_COST, balance())
        assertEquals(3, ai.calls.get())
    }

    @Test
    fun `simultaneous retries of one start open one conversation`() {
        val results = together { service.start(userId, startRequest("s-same")) }

        assertEquals(1, results.map { it.getOrThrow().sessionId }.distinct().size)
        assertEquals(1, ai.calls.get())
    }

    @Test
    fun `simultaneous turns never pass the paid ones`() {
        val sessionId = service.start(userId, startRequest("s-1")).sessionId
        jdbc.update("UPDATE conversation_sessions SET turns_paid = turns_used + 1 WHERE id = ?", sessionId)
        ai.calls.set(0)

        val results = together { service.turn(userId, sessionId, ConversationTurnRequest("t-$it", "Hallo $it")) }

        assertEquals(1, results.count { it.isSuccess })
        assertEquals(9, results.count { it.exceptionOrNull() is ConversationBlockUsedUpException })
        assertEquals(1, ai.calls.get())
    }

    @Test
    fun `simultaneous keep-talking retries of one turn buy one block`() {
        val sessionId = service.start(userId, startRequest("s-1")).sessionId
        jdbc.update("UPDATE conversation_sessions SET turns_paid = turns_used WHERE id = ?", sessionId)
        val before = balance()

        val results = together {
            service.turn(userId, sessionId, ConversationTurnRequest("t-1", "Weiter", extendBlock = true))
        }

        assertEquals(1, results.map { it.getOrThrow().reply }.distinct().size)
        assertEquals(before - BLOCK_COST, balance())
    }

    @Test
    fun `simultaneous ends write one recap`() {
        val sessionId = service.start(userId, startRequest("s-1")).sessionId
        service.turn(userId, sessionId, ConversationTurnRequest("t-1", "Hallo"))
        ai.calls.set(0)

        val results = together { service.end(userId, sessionId) }

        assertTrue(results.all { it.isSuccess })
        assertEquals(1, ai.calls.get())
    }

    @Test
    fun `a failed first conversation leaves the next one free`() {
        val before = balance()
        ai.failNext = true
        assertTrue(runCatching { service.start(userId, startRequest("s-1")) }.isFailure)

        service.start(userId, startRequest("s-2"))

        assertEquals(before, balance())
    }

    @Test
    fun `a lease left behind by a crash runs out`() {
        val sessionId = service.start(userId, startRequest("s-1")).sessionId
        jdbc.update("UPDATE conversation_sessions SET busy_until = TIMESTAMP '2020-01-01 00:00:00' WHERE id = ?", sessionId)

        val reply = service.turn(userId, sessionId, ConversationTurnRequest("t-1", "Hallo"))

        assertEquals(ConversationService.TURNS_PER_BLOCK - 1, reply.turnsLeft)
    }

    private fun balance() = credits.balance(userId).balance

    private fun startRequest(clientId: String) = StartConversationRequest(
        clientSessionId = clientId,
        language = "de",
        nativeLanguage = "en",
        options = ConversationOptionsDto(dueWords = false),
    )

    private fun <T> together(call: (Int) -> T): List<Result<T>> = Executors.newFixedThreadPool(REQUESTS).use { pool ->
        val go = CountDownLatch(1)
        val futures = (0 until REQUESTS).map { index ->
            pool.submit(Callable {
                go.await()
                runCatching { call(index) }
            })
        }
        go.countDown()
        futures.map { it.get() }
    }

    private companion object {
        const val EMAIL = "concurrent-talker@gmail.com"
        const val REQUESTS = 10
        const val BLOCK_COST = 10
    }
}
