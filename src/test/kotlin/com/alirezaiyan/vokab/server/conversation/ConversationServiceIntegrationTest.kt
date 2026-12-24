package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.ai.AiClient
import com.alirezaiyan.vokab.server.ai.AiOperation
import com.alirezaiyan.vokab.server.ai.ChatMessage
import com.alirezaiyan.vokab.server.credits.CreditService
import com.alirezaiyan.vokab.server.shared.ConversationBlockUsedUpException
import com.alirezaiyan.vokab.server.shared.ConversationExpiredException
import com.alirezaiyan.vokab.server.shared.InsufficientCreditsException
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Answers from a queue and records every chat call; unused one-shot methods fail loudly. */
class FakeConversationAi : AiClient {
    val calls: MutableList<Triple<String, List<ChatMessage>, AiOperation>> = Collections.synchronizedList(mutableListOf())
    val answers = ArrayDeque<String?>()

    override fun chat(system: String, messages: List<ChatMessage>, operation: AiOperation): String? {
        calls += Triple(system, messages, operation)
        return synchronized(answers) { answers.removeFirstOrNull() }
    }

    override fun complete(prompt: String, operation: AiOperation): String? = error("not used")

    override fun completeWithImage(jpegBase64: String, prompt: String, operation: AiOperation): String? =
        error("not used")

    fun reset() {
        calls.clear()
        answers.clear()
    }
}

@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(ConversationServiceIntegrationTest.AiConfig::class)
class ConversationServiceIntegrationTest {

    @TestConfiguration
    class AiConfig {
        @Bean
        @Primary
        fun fakeConversationAi() = FakeConversationAi()
    }

    @Autowired lateinit var service: ConversationService
    @Autowired lateinit var ai: FakeConversationAi
    @Autowired lateinit var testUserHelper: TestUserHelper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var sessions: ConversationSessionRepository
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var memoryService: LearnerMemoryService
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var transcriptCleanup: TranscriptCleanup
    @Autowired lateinit var idle: IdleConversations

    private lateinit var user: User
    private lateinit var other: User

    @BeforeAll
    fun setupUsers() {
        user = testUserHelper.saveAndCommit(User(email = "talker@gmail.com", name = "Tara Talker"))
        other = testUserHelper.saveAndCommit(User(email = "other-talker@gmail.com", name = "Otto Other"))
    }

    @AfterAll
    fun teardownUsers() {
        clear()
        testUserHelper.deleteByEmail("talker@gmail.com")
        testUserHelper.deleteByEmail("other-talker@gmail.com")
    }

    @BeforeEach
    fun setup() {
        clear()
        ai.reset()
    }

    private fun clear() {
        jdbc.update("DELETE FROM conversation_sessions")
        jdbc.update("DELETE FROM conversation_learner_memory")
        // A fresh wallet (signup bonus + free allowance) for every test
        jdbc.update("DELETE FROM credit_transactions WHERE user_id IN (?, ?)", user.requireId(), other.requireId())
        jdbc.update("DELETE FROM credit_wallets WHERE user_id IN (?, ?)", user.requireId(), other.requireId())
    }

    private fun balance() = credits.balance(user.requireId()).balance

    /** The first conversation is free; tests about paying start from the second one. */
    private fun useFreeConversation() = start("s-free")

    private fun useUpPaidTurns(sessionId: Long) {
        jdbc.update("UPDATE conversation_sessions SET turns_paid = turns_used WHERE id = ?", sessionId)
    }

    private fun start(clientId: String = "s-1", corrections: Boolean = true): StartConversationResponse {
        ai.answers += """{"reply": "Hallo! Was darf es sein?", "correction": null}"""
        return service.start(
            user.requireId(),
            StartConversationRequest(
                clientSessionId = clientId,
                language = "de",
                nativeLanguage = "en",
                level = "a2",
                scenario = Scenario.CAFE,
                options = ConversationOptionsDto(corrections = corrections, dueWords = false, recap = true),
            ),
        )
    }

    @Test
    fun `start stores the opening and a retry returns the same session without a model call`() {
        val first = start()
        val retry = service.start(
            user.requireId(),
            StartConversationRequest(clientSessionId = "s-1", language = "de", nativeLanguage = "en"),
        )

        assertEquals("Hallo! Was darf es sein?", first.opening.reply)
        assertEquals(first.sessionId, retry.sessionId)
        assertEquals(1, ai.calls.size)
        val (system, messages, operation) = ai.calls.single()
        assertEquals(AiOperation.CONVERSATION_TURN, operation)
        assertTrue("German" in system && "A2" in system && "café" in system, system)
        assertEquals(ConversationPrompts.OPENING_CUE, messages.single().text)
    }

    @Test
    fun `turn sends the history and returns the reply with its correction`() {
        val session = start()
        ai.answers += """```json
            {"reply": "Gern! Mit Milch?", "correction": {"original": "Ich möchten", "corrected": "Ich möchte", "note": "möchte with ich"}}
            ```"""

        val reply = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", " Ich möchten Kaffee "))

        assertEquals("Gern! Mit Milch?", reply.reply)
        assertEquals("Ich möchte", reply.correction?.corrected)
        val messages = ai.calls.last().second.map { it.role to it.text }
        assertEquals(
            listOf(
                ChatMessage.Role.USER to ConversationPrompts.OPENING_CUE,
                ChatMessage.Role.ASSISTANT to "Hallo! Was darf es sein?",
            ),
            messages.dropLast(1),
        )
        val (role, text) = messages.last()
        assertEquals(ChatMessage.Role.USER, role)
        assertTrue(text.startsWith("Ich möchten Kaffee\n\n(Note from the app:"), text)
    }

    @Test
    fun `a correction that does not quote this message is dropped`() {
        val session = start()
        ai.answers += """{"reply": "Schön!", "correction": """ +
            """{"original": "mein Katze", "corrected": "meine Katze", "note": "x", "spoken": false}}"""

        val reply = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Sie schläft viel"))

        assertEquals("Schön!", reply.reply)
        assertNull(reply.correction)
    }

    @Test
    fun `retried turn returns the stored reply without calling the model again`() {
        val session = start()
        ai.answers += """{"reply": "Gern!", "correction": null}"""
        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Einen Kaffee"))

        val retry = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Einen Kaffee"))

        assertEquals("Gern!", retry.reply)
        assertEquals(2, ai.calls.size)
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM conversation_turns", Int::class.java))
    }

    @Test
    fun `unspeakable model output fails the turn and stores nothing`() {
        val session = start()
        ai.answers += """{"reply": "(smiles)", "correction": null}"""

        assertThrows<UpstreamServiceException> {
            service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Hallo"))
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM conversation_turns", Int::class.java))
    }

    @Test
    fun `another user's session is not found`() {
        val session = start()

        assertThrows<NoSuchElementException> {
            service.turn(other.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Hallo"))
        }
    }

    private fun idleFor(sessionId: Long, time: Duration) {
        val stored = sessions.findById(sessionId).orElseThrow()
        stored.lastTurnAt = Instant.now(clock).minus(time)
        sessions.save(stored)
    }

    private fun talk(sessionId: Long, turnId: String = "t-1") {
        ai.answers += """{"reply": "Gern!", "correction": null}"""
        service.turn(user.requireId(), sessionId, ConversationTurnRequest(turnId, "Einen Kaffee"))
    }

    @Test
    fun `a conversation paused for days goes on, one past the resume window does not`() {
        val id = start().sessionId
        idleFor(id, Duration.ofDays(6))
        talk(id)

        idleFor(id, ConversationService.RESUME_WINDOW.plusMinutes(1))

        assertThrows<ConversationExpiredException> {
            service.turn(user.requireId(), id, ConversationTurnRequest("t-2", "Hallo"))
        }
        assertNull(service.current(user.requireId()).conversation)
    }

    @Test
    fun `the conversation left open can be picked up with its lines`() {
        assertNull(service.current(user.requireId()).conversation)
        val id = start().sessionId
        talk(id)

        val open = assertNotNull(service.current(user.requireId()).conversation)

        assertEquals(id, open.sessionId)
        assertEquals("Hallo! Was darf es sein?", open.opening)
        assertEquals(listOf(PastTurnDto("Einen Kaffee", "Gern!", null)), open.turns)
        assertEquals(ConversationService.TURNS_PER_BLOCK - 1, open.turnsLeft)
        assertNull(service.current(other.requireId()).conversation)

        ai.answers += """{"summary": "Coffee."}"""
        service.end(user.requireId(), id)
        assertNull(service.current(user.requireId()).conversation)
    }

    @Test
    fun `a recap that fails keeps the conversation open so it can be asked for again`() {
        val id = start().sessionId
        talk(id)
        ai.answers += null

        assertThrows<UpstreamServiceException> { service.end(user.requireId(), id) }

        ai.answers += """{"summary": "You ordered coffee."}"""
        assertEquals("You ordered coffee.", service.end(user.requireId(), id).recap?.summary)
    }

    @Test
    fun `an abandoned conversation is reviewed once another one replaced it or it can't be continued`() {
        val old = start("s-old").sessionId
        talk(old)
        idleFor(old, IdleConversations.IDLE.plusMinutes(1))
        idle.reviewAbandoned()
        assertEquals(ConversationStatus.ACTIVE, sessions.findById(old).orElseThrow().status, "still the latest one")

        val latest = start("s-new").sessionId
        talk(latest)
        ai.answers += """{"summary": "Coffee.", "facts": ["Drinks coffee"]}"""
        idle.reviewAbandoned()

        assertEquals(ConversationStatus.ENDED, sessions.findById(old).orElseThrow().status)
        assertEquals(listOf("Drinks coffee"), memoryService.get(user.requireId(), "de").facts)
        assertEquals(ConversationStatus.ACTIVE, sessions.findById(latest).orElseThrow().status)

        idleFor(latest, ConversationService.RESUME_WINDOW.plusMinutes(1))
        idle.reviewAbandoned() // no recap this time: it is closed all the same
        assertEquals(ConversationStatus.ENDED, sessions.findById(latest).orElseThrow().status)
    }

    @Test
    fun `end writes the recap once and closes the session`() {
        val session = start()
        ai.answers += """{"reply": "Gern!", "correction": null}"""
        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Einen Kaffee bitte"))
        ai.answers += """{"summary": "You ordered coffee.", "mistakes": [],
            "newWords": [{"term": "die Rechnung", "translation": "the bill"}, {"term": "Die Rechnung", "translation": "bill"}]}"""

        val ended = service.end(user.requireId(), session.sessionId)
        val again = service.end(user.requireId(), session.sessionId)

        val recap = assertNotNull(ended.recap)
        assertEquals("You ordered coffee.", recap.summary)
        assertEquals(listOf(RecapWordDto("die Rechnung", "the bill")), recap.newWords)
        assertEquals(recap, again.recap)
        assertEquals(AiOperation.CONVERSATION_RECAP, ai.calls.last().third)
        assertEquals(3, ai.calls.size)
        assertThrows<ConversationExpiredException> {
            service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-2", "Noch etwas"))
        }
    }

    @Test
    fun `end without any learner turn skips the recap`() {
        val session = start()

        assertNull(service.end(user.requireId(), session.sessionId).recap)
        assertEquals(1, ai.calls.size)
    }

    @Test
    fun `the next conversation remembers facts and mistake patterns from the last one`() {
        val first = start("s-1")
        ai.answers += """{"reply": "Schön!", "correction": null}"""
        service.turn(user.requireId(), first.sessionId, ConversationTurnRequest("t-1", "Heute ich habe gearbeitet"))
        ai.answers += """{"summary": "Work talk.", "mistakes": [], "newWords": [],
            "facts": ["Works as a software developer"],
            "wrongPatterns": [{"pattern": "Verb in second position", "example": "Heute ich habe -> Heute habe ich", "times": 2}],
            "rightPatterns": [], "nextFocus": "Verb in second position"}"""
        service.end(user.requireId(), first.sessionId)

        start("s-2")

        val system = ai.calls.last().first
        assertTrue("Works as a software developer" in system, system)
        assertTrue("Verb in second position: Heute ich habe -> Heute habe ich (2 times)" in system, system)
        assertTrue("Today's focus: Verb in second position" in system, system)
        assertTrue("about level A2" in system, system)
    }

    @Test
    fun `the learner can read and erase what the partner remembers`() {
        val session = start()
        ai.answers += """{"reply": "Schön!", "correction": null}"""
        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Ich habe einen Hund"))
        ai.answers += """{"summary": "Dogs.", "facts": ["Has a dog", "Lives in Vienna"], "level": "b1",
            "wrongPatterns": [{"pattern": "Neuter articles", "example": "meine Büro -> mein Büro", "times": 1}]}"""
        service.end(user.requireId(), session.sessionId)

        val remembered = memoryService.get(user.requireId(), "de")
        assertEquals(listOf("Has a dog", "Lives in Vienna"), remembered.facts)
        assertEquals("B1", remembered.level)

        val afterForget = memoryService.forget(
            user.requireId(),
            ForgetMemoryRequest(language = "de", fact = "has a dog", pattern = "Neuter articles"),
        )
        assertEquals(listOf("Lives in Vienna"), afterForget.facts)
        assertEquals(emptyList(), afterForget.patterns)

        memoryService.clear(user.requireId(), "de")
        assertEquals(0, memoryService.get(user.requireId(), "de").sessions)
        assertEquals(emptyList(), memoryService.get(other.requireId(), "de").facts)
    }

    @Test
    fun `a turn tells the partner which corrections it already gave`() {
        val session = start()
        ai.answers += """{"reply": "Gern!", "correction": """ +
            """{"original": "Ich möchten", "corrected": "Ich möchte", "note": "x", "spoken": true}}"""
        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Ich möchten Kaffee"))
        ai.answers += """{"reply": "Toll!", "correction": null}"""

        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-2", "Mit Milch"))

        val (system, messages) = ai.calls.last()
        assertTrue("\"Ich möchten\" -> \"Ich möchte\"" in messages.last().text)
        assertEquals(ai.calls.first().first, system) // unchanged all session, or the provider can't cache it
        assertTrue("You corrected something out loud last turn" in messages.last().text)
    }

    @Test
    fun `a correction shown only on screen does not count as spoken`() {
        val session = start()
        ai.answers += """{"reply": "Gern!", "correction": """ +
            """{"original": "Ich möchten", "corrected": "Ich möchte", "note": "x", "spoken": false}}"""
        val shown = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Ich möchten"))
        ai.answers += """{"reply": "Toll!", "correction": null}"""

        service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-2", "Mit Milch"))

        assertEquals("Ich möchte", shown.correction?.corrected)
        val (system, messages) = ai.calls.last()
        assertTrue("\"Ich möchten\" -> \"Ich möchte\"" in messages.last().text)
        assertEquals(ai.calls.first().first, system) // unchanged all session, or the provider can't cache it
        assertTrue("correct it out loud this time" in messages.last().text)
    }

    @Test
    fun `unknown language is rejected before any model call`() {
        assertThrows<IllegalArgumentException> {
            service.start(
                user.requireId(),
                StartConversationRequest(clientSessionId = "s-x", language = "zz", nativeLanguage = "en"),
            )
        }
        assertTrue(ai.calls.isEmpty())
    }

    @Test
    fun `the first conversation is free`() {
        assertTrue(service.isFirstConversation(user.requireId()))
        val before = balance()

        val session = start()

        assertEquals(before, balance())
        assertEquals(ConversationService.TURNS_PER_BLOCK, session.turnsLeft)
        assertFalse(service.isFirstConversation(user.requireId()))
    }

    @Test
    fun `a reply that repeats the last line is asked again`() {
        val session = start()
        ai.answers += """{"reply": "Hallo! Was darf es sein?", "correction": null}"""
        ai.answers += """{"reply": "Ein Kaffee, gern!", "correction": null}"""

        val reply = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Einen Kaffee"))

        assertEquals("Ein Kaffee, gern!", reply.reply)
        assertEquals(3, ai.calls.size)
    }

    @Test
    fun `starting spends one block and the turns it buys`() {
        useFreeConversation()
        val before = balance()

        val session = start()

        assertEquals(before - BLOCK_COST, balance())
        assertEquals(ConversationService.TURNS_PER_BLOCK, session.turnsLeft)
        ai.answers += """{"reply": "Gern!", "correction": null}"""
        val reply = service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Einen Kaffee"))
        assertEquals(ConversationService.TURNS_PER_BLOCK - 1, reply.turnsLeft)
        assertEquals(before - BLOCK_COST, balance())
    }

    @Test
    fun `ending a paid conversation before the first turn gives its credits back once`() {
        useFreeConversation()
        val before = balance()
        val id = start("s-2").sessionId
        assertTrue(balance() < before)

        service.end(user.requireId(), id)
        service.end(user.requireId(), id)

        assertEquals(before, balance())
    }

    @Test
    fun `a used conversation keeps its price`() {
        useFreeConversation()
        val id = start("s-2").sessionId
        val afterStart = balance()
        ai.answers += """{"reply": "Gern!", "correction": null}"""
        service.turn(user.requireId(), id, ConversationTurnRequest("t-1", "Einen Kaffee, bitte"))

        ai.answers += """{"summary": "Coffee."}"""
        service.end(user.requireId(), id)

        assertEquals(afterStart, balance())
    }

    @Test
    fun `an abandoned conversation is refunded once idle and can't be reopened`() {
        useFreeConversation()
        val before = balance()
        val id = start("s-2").sessionId

        idle.refundUnused()
        assertTrue(balance() < before, "still within its idle time")

        idleFor(id, IdleConversations.IDLE.plusSeconds(1))
        idle.refundUnused()

        assertEquals(before, balance())
        assertThrows<ConversationExpiredException> { start("s-2") }
    }

    @Test
    fun `a failed opening is refunded`() {
        useFreeConversation()
        val before = balance()
        ai.answers += null

        assertThrows<UpstreamServiceException> {
            service.start(user.requireId(), StartConversationRequest("s-fail", "de", "en"))
        }

        assertEquals(before, balance())
    }

    @Test
    fun `a turn past the paid ones needs the learner's yes and then buys a block`() {
        val session = start()
        useUpPaidTurns(session.sessionId)
        val before = balance()

        assertThrows<ConversationBlockUsedUpException> {
            service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Noch einen"))
        }
        assertEquals(1, ai.calls.size)
        assertEquals(before, balance())

        ai.answers += """{"reply": "Klar!", "correction": null}"""
        val reply = service.turn(
            user.requireId(),
            session.sessionId,
            ConversationTurnRequest("t-1", "Noch einen", extendBlock = true),
        )

        assertEquals("Klar!", reply.reply)
        assertEquals(ConversationService.TURNS_PER_BLOCK - 1, reply.turnsLeft)
        assertEquals(before - BLOCK_COST, balance())
    }

    @Test
    fun `a failed reply in a new block is refunded`() {
        val session = start()
        useUpPaidTurns(session.sessionId)
        val before = balance()
        ai.answers += null

        assertThrows<UpstreamServiceException> {
            service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-1", "Hallo", extendBlock = true))
        }

        assertEquals(before, balance())
    }

    @Test
    fun `without credits a conversation does not start`() {
        useFreeConversation()
        ai.calls.clear()
        balance() // creates the wallet
        jdbc.update(
            "UPDATE credit_wallets SET allowance_remaining = 0, bonus_balance = 0 WHERE user_id = ?",
            user.requireId(),
        )

        assertThrows<InsufficientCreditsException> { start() }

        assertTrue(ai.calls.isEmpty())
        assertNull(sessions.findByUserIdAndClientSessionId(user.requireId(), "s-1"))
    }

    @Test
    fun `a long conversation keeps the start of its history for several turns`() {
        val session = start()
        val firstLines = (1..26).map { i ->
            ai.answers += """{"reply": "Antwort $i", "correction": null}"""
            jdbc.update("UPDATE conversation_sessions SET turns_paid = 99 WHERE id = ?", session.sessionId)
            service.turn(user.requireId(), session.sessionId, ConversationTurnRequest("t-$i", "Satz $i"))
            ai.calls.last().second.first().text
        }

        assertEquals(listOf(ConversationPrompts.OPENING_CUE, "Satz 9", "Satz 17"), firstLines.distinct())
    }

    @Test
    fun `old transcripts are deleted, the session and recent ones stay`() {
        val (old, recent) = listOf("s-old", "s-new").map { id ->
            start(id).sessionId.also {
                ai.answers += """{"reply": "Gern!", "correction": null}"""
                service.turn(user.requireId(), it, ConversationTurnRequest("t-1", "Einen Kaffee"))
            }
        }
        val stored = sessions.findById(old).orElseThrow()
        stored.lastTurnAt = Instant.now(clock).minus(Duration.ofDays(91))
        sessions.save(stored)

        transcriptCleanup.deleteOldTranscripts()

        assertEquals(
            listOf(recent),
            jdbc.queryForList("SELECT session_id FROM conversation_turns", Long::class.java),
        )
        assertTrue(sessions.existsById(old))
    }

    private companion object {
        const val BLOCK_COST = 15
    }
}
