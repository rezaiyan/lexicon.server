package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.ai.AiCallTracker
import com.alirezaiyan.vokab.server.ai.AiOperation
import com.alirezaiyan.vokab.server.ai.AiUsageReport
import com.alirezaiyan.vokab.server.ai.ChatMessage
import com.alirezaiyan.vokab.server.ai.OpenRouterClient
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.OpenRouterConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.web.client.RestClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Clock

/**
 * What only the real provider can tell: that it accepts our JSON schemas and that a conversation is
 * read from its prompt cache. Costs a few cents:
 *
 *   RUN_AI_EVAL=true OPENROUTER_API_KEY=... ./gradlew test --tests '*AiProviderEvalTest' -i
 */
@EnabledIfEnvironmentVariable(named = "RUN_AI_EVAL", matches = "true")
class AiProviderEvalTest {

    private val usage = mutableListOf<AiUsageReport>()
    private val client = OpenRouterClient(
        RestClient.builder(),
        AppProperties(
            openrouter = OpenRouterConfig(
                apiKey = System.getenv("OPENROUTER_API_KEY").orEmpty(),
                conversationModel = "anthropic/claude-sonnet-5.5",
                conversationReasoning = "minimal",
            ),
        ),
        SimpleMeterRegistry(),
        AiCallTracker(Clock.systemUTC()),
        { operation, model, report -> usage += report.also { println("${operation.tag} · $model · $it") } },
    ) {}

    @Test
    fun `every schema is accepted and answered with bare JSON`() {
        AiOperation.entries.filter { it.schema != null && !it.conversation }.forEach { operation ->
            val answer = client.complete("Fill in the requested fields with a short, plausible example.", operation)
            val json = jacksonObjectMapper().readTree(answer.orEmpty())

            @Suppress("UNCHECKED_CAST")
            val required = operation.schema?.get("required") as List<String>
            assertTrue(required.all(json::has), "${operation.tag}: $answer")
        }
    }

    @Test
    fun `a later turn of a conversation is read from the cache`() {
        val system = ConversationPrompts.system(
            PartnerBrief(
                language = "German", nativeLanguage = "English", level = "A2", scenario = Scenario.CAFE,
                corrections = true, focusWords = listOf("Kuchen"),
                memory = LearnerMemory(facts = listOf("Test run ${System.nanoTime()}")),
                sessionCorrections = emptyList(), turnsSinceCorrection = null,
            ),
        )
        val history = mutableListOf(ChatMessage(ChatMessage.Role.USER, ConversationPrompts.OPENING_CUE))
        listOf("Einen Kaffee bitte", "Mit Milch", "Danke, das ist alles").forEach { line ->
            val reply = client.chat(system, history, AiOperation.CONVERSATION_TURN).orEmpty()
            history += ChatMessage(ChatMessage.Role.ASSISTANT, ConversationReplyParser.parseReply(reply)!!.reply)
            history += ChatMessage(ChatMessage.Role.USER, line)
        }
        client.chat(system, history, AiOperation.CONVERSATION_TURN)

        // Not every turn: OpenRouter now and then moves a session to another upstream provider
        assertTrue(usage.any { (it.cachedTokens ?: 0) > 0 }, "nothing cached: $usage")
    }
}
