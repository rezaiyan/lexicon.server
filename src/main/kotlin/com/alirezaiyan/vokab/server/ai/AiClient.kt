package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.shared.UpstreamServiceException

/**
 * Output cap for list answers: a dense page photo or a 150-item suggestion list (plus headroom) at
 * ~40 tokens per item in non-Latin scripts still fits.
 */
private const val LIST_MAX_TOKENS = 8192

/** Comeback rescue: word picks with reasons, several candidate pushes and two outros, as JSON. */
private const val RESCUE_MAX_TOKENS = 2048

/**
 * What a model call is for; [tag] labels the `ai.requests` metric and log lines. A [judge] call
 * checks another call's output and runs on `app.openrouter.judge-model` when that is set.
 * [maxTokens] caps the answer; null means `app.openrouter.max-tokens` (short answers).
 */
enum class AiOperation(
    val tag: String,
    val judge: Boolean = false,
    val maxTokens: Int? = null,
    /** Runs on the conversation model when one is configured. */
    val conversation: Boolean = false,
) {
    IMAGE_EXTRACTION("image extraction", maxTokens = LIST_MAX_TOKENS),
    CELEBRATION_INSIGHT("celebration insight"),
    STREAK_RESET_WARNING("streak reset warning"),
    DAILY_INSIGHT("daily insight"),
    /** No longer called, but `ai_usage` rows still name them. */
    MILESTONE_MESSAGE("milestone message"),
    STREAK_REMINDER("streak reminder"),
    TRANSLATION("translation"),
    EXAMPLE_SENTENCE("example sentence"),
    SUGGEST_VOCABULARY("suggest vocabulary", maxTokens = LIST_MAX_TOKENS),
    NOTIFICATION_ADVICE("notification advice"),
    COMEBACK_RESCUE("comeback rescue", maxTokens = RESCUE_MAX_TOKENS),
    COMEBACK_RESCUE_JUDGE("comeback rescue judge", judge = true),
    INSTRUCTION_GUARD("instruction guard", judge = true),

    /** One spoken reply of the voice partner (1–3 sentences plus an optional correction, as JSON). */
    CONVERSATION_TURN("conversation turn", maxTokens = 400, conversation = true),

    /** End-of-session summary, mistakes and new words, as JSON. */
    CONVERSATION_RECAP("conversation recap", maxTokens = 1500, conversation = true),
}

/** One message of a multi-turn [AiClient.chat]: the learner ([USER]) or the model ([ASSISTANT]). */
data class ChatMessage(val role: Role, val text: String) {
    enum class Role(val wire: String) { USER("user"), ASSISTANT("assistant") }
}

/** One-shot chat completion with the configured model. */
interface AiClient {

    /**
     * Sends [prompt] as a single user message; the trimmed answer, or `null` when the model
     * returned no text.
     *
     * @throws UpstreamServiceException on HTTP, transport or API errors
     */
    fun complete(prompt: String, operation: AiOperation): String?

    /** As [complete], with a JPEG image (base64) placed before the prompt. */
    fun completeWithImage(jpegBase64: String, prompt: String, operation: AiOperation): String?

    /**
     * A conversation: [system] instructions, then [messages] in order (the last one is usually the
     * user's). The trimmed answer, or `null` when the model returned no text.
     *
     * @throws UpstreamServiceException on HTTP, transport or API errors
     */
    fun chat(system: String, messages: List<ChatMessage>, operation: AiOperation): String?
}
