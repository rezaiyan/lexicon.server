package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.ai.AiClient
import com.alirezaiyan.vokab.server.ai.AiOperation
import com.alirezaiyan.vokab.server.ai.ChatMessage
import com.alirezaiyan.vokab.server.credits.CreditService
import com.alirezaiyan.vokab.server.shared.ConversationBlockUsedUpException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Two real conversations between the partner and a simulated A2 learner (the same model, playing a
 * learner who makes typical mistakes), printed for a human to read. Costs real tokens, so it only
 * runs on request:
 *
 *   RUN_AI_EVAL=true OPENROUTER_API_KEY=... ./gradlew test --tests '*ConversationEvalTest' -i
 *
 * Asserts only the plumbing (credits, the paid-turn cap, memory written); the tutoring quality is
 * judged by reading the transcript.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RUN_AI_EVAL", matches = "true")
class ConversationEvalTest {

    @Autowired lateinit var service: ConversationService
    @Autowired lateinit var memory: LearnerMemoryService
    @Autowired lateinit var credits: CreditService
    @Autowired lateinit var ai: AiClient
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var testUserHelper: TestUserHelper

    private val user by lazy { testUserHelper.saveAndCommit(User(email = EMAIL, name = "Sam Eval")) }

    @AfterAll
    fun cleanUp() {
        jdbc.update("DELETE FROM conversation_sessions WHERE user_id = ?", user.requireId())
        jdbc.update("DELETE FROM conversation_learner_memory WHERE user_id = ?", user.requireId())
        jdbc.update("DELETE FROM credit_transactions WHERE user_id = ?", user.requireId())
        jdbc.update("DELETE FROM credit_wallets WHERE user_id = ?", user.requireId())
        testUserHelper.deleteByEmail(EMAIL)
    }

    @Test
    fun `two conversations with a simulated learner`() {
        val id = user.requireId()
        credits.grantBonus(id, EVAL_GRANT, "conversation eval") // a new user's 20 credits cover only two blocks
        val balanceBefore = credits.balance(id).balance

        val first = talk("cafe", Scenario.CAFE, turns = LEARNER_TURNS)
        println("\n── Credits: $balanceBefore before, ${credits.balance(id).balance} after one block")

        // The paid-turn cap: without a yes nothing happens, with one the same line buys the next block.
        jdbc.update("UPDATE conversation_sessions SET turns_paid = turns_used WHERE id = ?", first)
        assertThrows<ConversationBlockUsedUpException> {
            service.turn(id, first, ConversationTurnRequest("cap", "Noch eine Frage"))
        }
        val extended = service.turn(id, first, ConversationTurnRequest("cap", "Noch eine Frage", extendBlock = true))
        println("── Keep talking: \"${extended.reply}\" · ${extended.turnsLeft} turns left · " +
            "balance ${credits.balance(id).balance}")

        printEnd(first)
        val remembered = memory.load(id, "de")
        println("\n── Memory after the first conversation:\n$remembered")

        val second = talk("free", Scenario.FREE_TALK, turns = SECOND_TURNS)
        printEnd(second)
        println("\n── Memory after the second conversation:\n${memory.load(id, "de")}")
    }

    /** Starts a conversation and lets the simulated learner answer [turns] times; returns its id. */
    private fun talk(label: String, scenario: Scenario, turns: Int): Long {
        val start = service.start(
            user.requireId(),
            StartConversationRequest(
                clientSessionId = "eval-$label",
                language = "de",
                nativeLanguage = "en",
                level = "A2",
                scenario = scenario,
            ),
        )
        println("\n════ ${scenario.name} (A2) · ${start.turnsLeft} paid turns")
        println("PARTNER: ${start.opening.reply}")
        val seen = mutableListOf(ChatMessage(ChatMessage.Role.USER, start.opening.reply))
        repeat(turns) { i ->
            val line = ai.chat(LEARNER, seen, AiOperation.CONVERSATION_TURN).orEmpty().trim().trim('"')
            println("LEARNER: $line")
            val reply = service.turn(user.requireId(), start.sessionId, ConversationTurnRequest("$label-$i", line))
            reply.correction?.let {
                val how = if (it.spoken) "said out loud" else "on screen"
                println("   ✎ [$how] ${it.original} → ${it.corrected} (${it.note})")
            }
            println("PARTNER: ${reply.reply}")
            seen += ChatMessage(ChatMessage.Role.ASSISTANT, line)
            seen += ChatMessage(ChatMessage.Role.USER, reply.reply)
        }
        return start.sessionId
    }

    private fun printEnd(sessionId: Long) {
        val recap = service.end(user.requireId(), sessionId).recap
        println("\n── Recap: ${recap?.summary}")
        recap?.mistakes?.forEach { println("   • ${it.original} → ${it.corrected} (${it.note})") }
        recap?.newWords?.forEach { println("   + ${it.term} = ${it.translation}") }
    }

    private companion object {
        const val EMAIL = "conversation-eval@gmail.com"
        const val LEARNER_TURNS = 10
        const val SECOND_TURNS = 5
        const val EVAL_GRANT = 40
        val LEARNER = """
            You are Sam, 34, a software developer from Iran who moved to Berlin six months ago and is
            learning German at level A2. You are talking with a friendly German conversation partner.
            Answer the partner's last message as Sam would say it out loud: one or two short German
            sentences. Make the mistakes a real A2 learner makes, about one per answer: wrong article or
            case (der/die/das, den/dem), verb in the wrong place after "weil", "dass" or a time word,
            haben instead of sein in the Perfekt, wrong adjective endings. Sometimes give a short answer,
            sometimes ask something back, now and then mention your job, your cat Pishi or your
            German course. If the partner asks you to repeat, rephrase or give an example, do it, perhaps
            still with a small mistake. Output only Sam's words, no quotes or notes.
        """.trimIndent()
    }
}
