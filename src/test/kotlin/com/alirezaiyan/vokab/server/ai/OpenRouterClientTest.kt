package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.fixedClock
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.OpenRouterConfig
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import tools.jackson.module.kotlin.jacksonObjectMapper
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.io.IOException
import java.math.BigDecimal

class OpenRouterClientTest {

    private val chatUrl = "https://openrouter.ai/api/v1/chat/completions"
    private val mapper = jacksonObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val recorded = mutableListOf<Triple<AiOperation, String, AiUsageReport>>()

    private var budgetSpent = false

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = client(builder, "anthropic/claude-haiku-4.5")

    @Test
    fun `requests post the configured model with auth and attribution headers`() {
        val custom = RestClient.builder()
        val customServer = MockRestServiceServer.bindTo(custom).build()
        val customClient = client(custom, "anthropic/custom-model")
        customServer.expect(requestTo(chatUrl))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
            .andExpect(header("X-Title", "Vokab"))
            .andExpect(jsonPath("$.model").value("anthropic/custom-model"))
            .andExpect(jsonPath("$.messages[0].role").value("user"))
            .andExpect(jsonPath("$.messages[0].content[0].type").value("text"))
            .andExpect(jsonPath("$.messages[0].content[0].text").value("Translate"))
            .andRespond(answer("Hallo"))

        assertEquals("Hallo", customClient.complete("Translate", AiOperation.TRANSLATION))
        customServer.verify()
    }

    @Test
    fun `short answers are capped at the configured default max_tokens`() {
        expectChat()
            .andExpect(jsonPath("$.max_tokens").value(1024))
            .andRespond(answer("Hallo"))

        client.complete("Translate", AiOperation.TRANSLATION)
        server.verify()
    }

    @Test
    fun `list answers get their own larger max_tokens cap`() {
        expectChat()
            .andExpect(jsonPath("$.max_tokens").value(8192))
            .andRespond(answer("Hallo,hello"))

        client.complete("Suggest", AiOperation.SUGGEST_VOCABULARY)
        server.verify()
    }

    @Test
    fun `an image is sent as a JPEG data URL before the prompt`() {
        expectChat()
            .andExpect(jsonPath("$.messages[0].content[0].type").value("image_url"))
            .andExpect(jsonPath("$.messages[0].content[0].image_url.url").value("data:image/jpeg;base64,QUJD"))
            .andExpect(jsonPath("$.messages[0].content[1].text").value("Extract"))
            .andRespond(answer("Hallo,hello"))

        assertEquals("Hallo,hello", client.completeWithImage("QUJD", "Extract", AiOperation.IMAGE_EXTRACTION))
        server.verify()
    }

    @Test
    fun `complete returns the trimmed answer and counts it under the operation tag`() {
        expectChat().andRespond(answer("  {\"action\":\"send\"}  \n"))

        assertEquals("{\"action\":\"send\"}", client.complete("prompt", AiOperation.NOTIFICATION_ADVICE))
        assertEquals(
            1.0,
            meterRegistry.counter("ai.requests", "operation", "notification advice", "outcome", "success").count(),
        )
    }

    @Test
    fun `complete returns null for a blank or missing answer`() {
        expectChat().andRespond(answer("   "))
        expectChat().andRespond(json("""{"choices":[{"message":{"content":null}}]}"""))
        expectChat().andRespond(json("""{"choices":[]}"""))

        repeat(3) { assertNull(client.complete("prompt", AiOperation.TRANSLATION)) }
        assertEquals(3.0, meterRegistry.counter("ai.requests", "operation", "translation", "outcome", "empty").count())
    }

    @Test
    fun `an HTTP error status becomes UpstreamServiceException`() {
        repeat(2) { expectChat().andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)) }

        assertThrows<UpstreamServiceException> { client.complete("prompt", AiOperation.TRANSLATION) }
        assertEquals(1.0, meterRegistry.counter("ai.requests", "operation", "translation", "outcome", "error").count())
    }

    @Test
    fun `a network failure becomes UpstreamServiceException`() {
        expectChat().andRespond(withException(IOException("read timed out")))

        assertThrows<UpstreamServiceException> { client.complete("prompt", AiOperation.TRANSLATION) }
    }

    @Test
    fun `an API error field becomes UpstreamServiceException`() {
        expectChat().andRespond(json("""{"error":{"message":"model overloaded"}}"""))

        assertThrows<UpstreamServiceException> { client.complete("prompt", AiOperation.TRANSLATION) }
    }

    @Test
    fun `default model is the configured Haiku model`() {
        assertEquals("anthropic/claude-haiku-4.5", OpenRouterConfig().model)
    }

    @Test
    fun `requests ask OpenRouter to report usage`() {
        expectChat().andExpect(jsonPath("$.usage.include").value(true)).andRespond(answer("Hallo"))

        client.complete("Translate", AiOperation.TRANSLATION)
        server.verify()
    }

    @Test
    fun `an answered call reports its tokens and cost under the operation`() {
        expectChat().andRespond(
            json(
                mapper.writeValueAsString(
                    mapOf(
                        "choices" to listOf(mapOf("message" to mapOf("content" to "Hund,dog"))),
                        "usage" to mapOf("prompt_tokens" to 1200, "completion_tokens" to 340, "cost" to 0.00290),
                    )
                )
            )
        )

        client.completeWithImage("QUJD", "Extract", AiOperation.IMAGE_EXTRACTION)

        val (operation, model, usage) = recorded.single()
        assertEquals(AiOperation.IMAGE_EXTRACTION, operation)
        assertEquals("anthropic/claude-haiku-4.5", model)
        assertEquals(AiUsageReport(1200, 340, BigDecimal("0.0029")), usage.copy(latencyMs = null))
    }

    @Test
    fun `an empty answer is still recorded since it was billed`() {
        expectChat().andRespond(answer("  "))

        assertNull(client.complete("Translate", AiOperation.TRANSLATION))
        assertEquals(AiUsageReport(null, null, null), recorded.single().third.copy(latencyMs = null))
    }

    @Test
    fun `a failed call records no usage`() {
        repeat(2) { expectChat().andRespond(withStatus(HttpStatus.BAD_GATEWAY)) }

        assertThrows<UpstreamServiceException> { client.complete("Translate", AiOperation.TRANSLATION) }
        assertEquals(emptyList<Any>(), recorded)
    }

    @Test
    fun `a judging call uses the judge model when one is set, other calls keep the main model`() {
        val custom = RestClient.builder()
        val customServer = MockRestServiceServer.bindTo(custom).build()
        val judged = client(custom, "anthropic/writer", judgeModel = "anthropic/judge")
        customServer.expect(requestTo(chatUrl)).andExpect(jsonPath("$.model").value("anthropic/judge")).andRespond(answer("ok"))
        customServer.expect(requestTo(chatUrl)).andExpect(jsonPath("$.model").value("anthropic/writer")).andRespond(answer("ok"))

        judged.complete("Judge", AiOperation.COMEBACK_RESCUE_JUDGE)
        judged.complete("Write", AiOperation.COMEBACK_RESCUE)

        customServer.verify()
    }

    @Test
    fun `without a judge model a judging call uses the main model`() {
        expectChat().andExpect(jsonPath("$.model").value("anthropic/claude-haiku-4.5")).andRespond(answer("ok"))

        client.complete("Judge", AiOperation.COMEBACK_RESCUE_JUDGE)

        server.verify()
    }

    @Test
    fun `a busy provider is asked once more`() {
        expectChat().andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS))
        expectChat().andRespond(answer("Hallo"))

        assertEquals("Hallo", client.complete("Translate", AiOperation.TRANSLATION))
        server.verify()
    }

    @Test
    fun `an answer cut off at the limit is asked for again with twice the room, a list is kept`() {
        expectChat().andExpect(jsonPath("$.max_tokens").value(1024)).andRespond(cutOff("""{"reply": "Hal"""))
        expectChat().andExpect(jsonPath("$.max_tokens").value(2048)).andRespond(answer("""{"reply": "Hallo"}"""))
        expectChat().andRespond(cutOff("Hund,dog"))

        assertEquals("""{"reply": "Hallo"}""", client.chat("s", listOf(user("Hi")), AiOperation.CONVERSATION_TURN))
        assertEquals("Hund,dog", client.complete("Suggest", AiOperation.SUGGEST_VOCABULARY))
        server.verify()
        assertEquals(listOf("length", null, "length"), recorded.map { it.third.finishReason })
    }

    @Test
    fun `after repeated failures calls are refused without asking the provider`() {
        expectChat(times = 5).andRespond(json("""{"error":{"message":"down"}}"""))
        repeat(5) { assertThrows<UpstreamServiceException> { client.complete("p", AiOperation.TRANSLATION) } }

        // A sixth request would fail the test: the server expects none
        assertThrows<UpstreamServiceException> { client.complete("p", AiOperation.TRANSLATION) }
        assertEquals(1.0, meterRegistry.counter("ai.requests", "operation", "translation", "outcome", "blocked").count())
    }

    @Test
    fun `requests the provider can't accept don't pause everyone's calls`() {
        expectChat(times = 5).andRespond(withStatus(HttpStatus.BAD_REQUEST))
        expectChat().andRespond(answer("Hallo"))
        repeat(5) { assertThrows<UpstreamServiceException> { client.complete("p", AiOperation.TRANSLATION) } }

        assertEquals("Hallo", client.complete("p", AiOperation.TRANSLATION))
    }

    @Test
    fun `nothing is sent once the budget is spent`() {
        budgetSpent = true

        assertThrows<UpstreamServiceException> { client.complete("p", AiOperation.TRANSLATION) }
    }

    @Test
    fun `a conversation turn marks the repeated part for caching and asks for its schema`() {
        expectChat()
            .andExpect(jsonPath("$.messages[0].content[0].cache_control.type").value("ephemeral"))
            .andExpect(jsonPath("$.messages[1].content[0].cache_control").doesNotExist())
            .andExpect(jsonPath("$.messages[2].content[0].cache_control.type").value("ephemeral"))
            .andExpect(jsonPath("$.messages[3].content[0].cache_control").doesNotExist())
            .andExpect(jsonPath("$.session_id").isString)
            .andExpect(jsonPath("$.response_format.json_schema.strict").value(true))
            .andExpect(jsonPath("$.response_format.json_schema.schema.required[0]").value("reply"))
            .andRespond(answer("{}"))

        val history = listOf(user("a"), ChatMessage(ChatMessage.Role.ASSISTANT, "b"), user("c"))
        client.chat("system", history, AiOperation.CONVERSATION_TURN)
        server.verify()
    }

    private fun user(text: String) = ChatMessage(ChatMessage.Role.USER, text)

    private fun cutOff(text: String) = json(
        mapper.writeValueAsString(
            mapOf("choices" to listOf(mapOf("message" to mapOf("content" to text), "finish_reason" to "length"))),
        ),
    )

    private fun client(builder: RestClient.Builder, model: String, judgeModel: String = "") = OpenRouterClient(
        builder,
        AppProperties(
            openrouter = OpenRouterConfig(
                apiKey = "test-api-key", baseUrl = "https://openrouter.ai/api/v1", model = model, judgeModel = judgeModel,
            )
        ),
        meterRegistry,
        AiCallTracker(fixedClock()),
        { operation, model, usage -> recorded += Triple(operation, model, usage) },
        { if (budgetSpent) throw UpstreamServiceException("budget") },
    )

    private fun expectChat(times: Int = 1) = server.expect(ExpectedCount.times(times), requestTo(chatUrl))

    private fun answer(text: String) =
        json(mapper.writeValueAsString(mapOf("choices" to listOf(mapOf("message" to mapOf("content" to text))))))

    private fun json(body: String) = withSuccess(body, MediaType.APPLICATION_JSON)
}
