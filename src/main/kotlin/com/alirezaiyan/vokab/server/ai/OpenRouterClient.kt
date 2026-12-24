package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.shared.AiRestClient
import com.fasterxml.jackson.annotation.JsonInclude
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.shared.describe
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PreDestroy
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.client.body
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random

private val logger = KotlinLogging.logger {}

private const val CHAT_COMPLETIONS = "/chat/completions"

/**
 * [AiClient] over OpenRouter's chat-completions API. Calls are synchronous and bounded by
 * `app.openrouter.timeout-seconds` (the [AiRestClient] builder). Every call counts in
 * `ai.requests{operation,outcome}` and in [AiCallTracker]; every answered one reports its tokens and
 * cost to [AiUsageRecorder].
 *
 * A call is refused at once while the provider keeps failing ([AiCallTracker.circuitOpen]) or today's
 * [AiBudget] is spent. A busy provider (429, 5xx) and an answer cut off at max_tokens get one more try.
 */
@Component
@Suppress("TooManyFunctions") // one small step each: choose model, send, time-limit, retry, record
class OpenRouterClient(
    @AiRestClient restClientBuilder: RestClient.Builder,
    private val appProperties: AppProperties,
    private val meterRegistry: MeterRegistry,
    private val aiCallTracker: AiCallTracker,
    private val usageRecorder: AiUsageRecorder,
    private val budget: AiBudget,
) : AiClient {

    private val restClient: RestClient = restClientBuilder
        .baseUrl(appProperties.openrouter.baseUrl)
        .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer ${appProperties.openrouter.apiKey}")
        .defaultHeader("HTTP-Referer", "https://vokab.app")
        .defaultHeader("X-Title", "Vokab")
        .build()

    /** For calls with their own time limit; interrupting the thread also ends the HTTP request. */
    private val timedCalls = Executors.newVirtualThreadPerTaskExecutor()

    /**
     * [usage] asks OpenRouter to report the call's cost next to its token counts; [max_tokens]
     * bounds what one call can cost. [models] are tried in order when [model] is unavailable.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Suppress("ConstructorParameterNaming") // OpenRouter's wire names
    private data class ChatRequest(
        val model: String,
        val messages: List<Message>,
        val max_tokens: Int,
        val usage: UsageOption = UsageOption(include = true),
        val reasoning: ReasoningOption? = null,
        val models: List<String>? = null,
        val response_format: ResponseFormat? = null,
        /** Calls with the same id go to the same upstream provider, the only one that has their cache. */
        val session_id: String? = null,
    )

    @Suppress("ConstructorParameterNaming") // OpenRouter's wire name
    private data class ResponseFormat(val json_schema: JsonSchema, val type: String = "json_schema")

    private data class JsonSchema(val name: String, val schema: Map<String, Any>, val strict: Boolean = true)

    /** Thinking effort; a live voice reply can't wait for long reasoning (some models can't turn it off). */
    private data class ReasoningOption(val effort: String)

    private data class UsageOption(val include: Boolean)

    private data class Message(val role: String, val content: List<Content>)

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Suppress("ConstructorParameterNaming") // OpenRouter's wire names
    private data class Content(
        val type: String,
        val text: String? = null,
        val image_url: ImageUrl? = null,
        val cache_control: CacheControl? = null,
    )

    /** Everything up to the marked block is stored for five minutes and read back at a tenth of the price. */
    private data class CacheControl(val type: String = "ephemeral")

    private data class ImageUrl(val url: String)

    private data class ChatResponse(val choices: List<Choice>?, val error: ErrorDetail?, val usage: Usage? = null)

    @Suppress("ConstructorParameterNaming") // OpenRouter's wire names
    private data class Usage(
        val prompt_tokens: Int? = null,
        val completion_tokens: Int? = null,
        val cost: BigDecimal? = null,
        val prompt_tokens_details: PromptDetails? = null,
    )

    @Suppress("ConstructorParameterNaming") // OpenRouter's wire name
    private data class PromptDetails(val cached_tokens: Int? = null)

    @Suppress("ConstructorParameterNaming") // OpenRouter's wire name
    private data class Choice(val message: MessageContent, val finish_reason: String? = null)

    /** [content] is null when the model answered without text (e.g. refusal or tool call). */
    private data class MessageContent(val content: String?)

    private data class ErrorDetail(val message: String)

    override fun complete(prompt: String, operation: AiOperation): String? =
        send(listOf(userMessage(listOf(Content(type = "text", text = prompt)))), operation)

    override fun completeWithImage(jpegBase64: String, prompt: String, operation: AiOperation): String? =
        send(
            listOf(
                userMessage(
                    listOf(
                        Content(type = "image_url", image_url = ImageUrl(url = "data:image/jpeg;base64,$jpegBase64")),
                        Content(type = "text", text = prompt),
                    ),
                ),
            ),
            operation,
        )

    override fun chat(system: String, messages: List<ChatMessage>, operation: AiOperation): String? =
        send(
            listOf(textMessage("system", system, cached = operation.cachePrefix)) +
                // The last message carries notes for this turn only; the one before it ends what the next call repeats
                messages.mapIndexed { i, message ->
                    val cached = operation.cachePrefix && i == messages.lastIndex - 1
                    textMessage(message.role.wire, message.text, cached)
                },
            operation,
        )

    private fun textMessage(role: String, text: String, cached: Boolean) = Message(
        role = role,
        content = listOf(Content(type = "text", text = text, cache_control = if (cached) CacheControl() else null)),
    )

    private fun userMessage(content: List<Content>) = Message(role = "user", content = content)

    private fun send(messages: List<Message>, operation: AiOperation): String? {
        if (aiCallTracker.circuitOpen) {
            countOutcome(operation, "blocked")
            throw UpstreamServiceException("OpenRouter ${operation.tag} skipped: the provider keeps failing")
        }
        budget.check()
        val result = runCatching { requestChat(messages, operation) }
        val outcome = when {
            result.isFailure -> "error"
            result.getOrNull() == null -> "empty"
            else -> "success"
        }
        countOutcome(operation, outcome)
        // An empty answer still means OpenRouter is reachable; a request it can't accept says nothing about it
        if (result.exceptionOrNull()?.isBadRequest() != true) aiCallTracker.record(success = result.isSuccess)
        return result.getOrThrow()
    }

    private fun countOutcome(operation: AiOperation, outcome: String) =
        meterRegistry.counter("ai.requests", "operation", operation.tag, "outcome", outcome).increment()

    private fun Throwable.isBadRequest(): Boolean =
        (cause as? RestClientResponseException)?.statusCode?.value() in BAD_REQUEST_STATUSES

    /** A judging call may use its own model, so a check isn't graded by the model that wrote the text. */
    private fun modelFor(operation: AiOperation): String {
        val config = appProperties.openrouter
        return when {
            operation.judge && config.judgeModel.isNotBlank() -> config.judgeModel
            operation.conversation && config.conversationModel.isNotBlank() -> config.conversationModel
            else -> config.model
        }
    }

    /** Backups for [model]; the voice partner's is the main model. */
    private fun fallbacksFor(model: String, operation: AiOperation): List<String>? {
        val config = appProperties.openrouter
        return listOfNotNull(config.model.takeIf { operation.conversation }, config.fallbackModel)
            .filter { it.isNotBlank() && it != model }
            .distinct()
            .ifEmpty { null }
    }

    private data class Answer(val text: String?, val cutOff: Boolean)

    private fun requestChat(messages: List<Message>, operation: AiOperation): String? {
        val maxTokens = operation.maxTokens ?: appProperties.openrouter.maxTokens
        val answer = exchange(messages, operation, maxTokens)
        if (!answer.cutOff) return answer.text
        logger.warn { "[OpenRouter] ${operation.tag} was cut off at $maxTokens tokens" }
        // A list cut off at the end is still useful, and asking for all of it again is expensive
        if (maxTokens >= LIST_MAX_TOKENS) return answer.text
        return exchange(messages, operation, maxTokens * 2).text
    }

    /** Response bodies are logged, never put into exception messages. */
    private fun exchange(messages: List<Message>, operation: AiOperation, maxTokens: Int): Answer {
        val model = modelFor(operation)
        val request = ChatRequest(
            model = model,
            messages = messages,
            max_tokens = maxTokens,
            reasoning = appProperties.openrouter.conversationReasoning
                .takeIf { operation.conversation && it.isNotBlank() }
                ?.let(::ReasoningOption),
            models = fallbacksFor(model, operation),
            response_format = operation.schema
                ?.let { ResponseFormat(JsonSchema(name = operation.name.lowercase(), schema = it)) },
            // The first message is the part every call of the session repeats
            session_id = if (operation.cachePrefix) sha256(messages.first().content.first().text.orEmpty()) else null,
        )
        val startedAt = System.nanoTime()
        val response = post(request, operation)
        val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        response?.error?.let { error ->
            logger.error { "[OpenRouter] ${operation.tag} API error: ${error.message}" }
            throw UpstreamServiceException("OpenRouter ${operation.tag} returned an error")
        }
        val choice = response?.choices?.firstOrNull()
        // Answered, even if empty: the call was billed
        response?.usage.let { usage ->
            usageRecorder.record(
                operation,
                model,
                AiUsageReport(
                    promptTokens = usage?.prompt_tokens,
                    completionTokens = usage?.completion_tokens,
                    costUsd = usage?.cost,
                    cachedTokens = usage?.prompt_tokens_details?.cached_tokens,
                    finishReason = choice?.finish_reason,
                    latencyMs = latencyMs,
                ),
            )
        }
        return Answer(choice?.message?.content?.trim()?.ifEmpty { null }, cutOff = choice?.finish_reason == "length")
    }

    private fun sha256(text: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    /** One request, repeated once after a short pause when the provider is busy or briefly down. */
    private fun post(request: ChatRequest, operation: AiOperation): ChatResponse? = try {
        try {
            withinTimeLimit(operation) { postOnce(request) }
        } catch (e: RestClientResponseException) {
            if (e.statusCode.value() !in RETRIED_STATUSES) throw e
            logger.warn { "[OpenRouter] ${operation.tag} HTTP ${e.statusCode.value()}, trying once more" }
            Thread.sleep(RETRY_PAUSE_MS + Random.nextLong(RETRY_PAUSE_MS))
            withinTimeLimit(operation) { postOnce(request) }
        }
    } catch (e: RestClientResponseException) {
        logger.error { "[OpenRouter] ${operation.tag} HTTP ${e.statusCode.value()}: ${e.responseBodyAsString}" }
        throw UpstreamServiceException("OpenRouter ${operation.tag} failed: ${e.describe()}", e)
    } catch (e: RestClientException) {
        logger.error { "[OpenRouter] ${operation.tag} failed: ${e.describe()}" }
        throw UpstreamServiceException("OpenRouter ${operation.tag} failed: ${e.describe()}", e)
    } catch (e: TimeoutException) {
        logger.error { "[OpenRouter] ${operation.tag} took longer than ${operation.timeoutSeconds} s" }
        throw UpstreamServiceException("OpenRouter ${operation.tag} timed out", e)
    }

    private fun postOnce(request: ChatRequest): ChatResponse? =
        restClient.post()
            .uri(CHAT_COMPLETIONS)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .body<ChatResponse>()

    private fun <T> withinTimeLimit(operation: AiOperation, call: () -> T): T {
        val seconds = operation.timeoutSeconds ?: return call()
        val running = timedCalls.submit(Callable { call() })
        return try {
            running.get(seconds, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            running.cancel(true)
        }
    }

    @PreDestroy
    fun close() = timedCalls.close()

    private companion object {
        val RETRIED_STATUSES = setOf(429, 500, 502, 503, 504, 529)

        /** The request itself was refused (bad image, prompt too long): not a sign of an outage. */
        val BAD_REQUEST_STATUSES = setOf(400, 413, 422)
        const val RETRY_PAUSE_MS = 400L
    }
}
