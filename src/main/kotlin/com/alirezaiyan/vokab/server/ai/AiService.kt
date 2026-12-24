package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.shared.UserFacingException
import com.alirezaiyan.vokab.server.study.ProgressStatsDto
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Duration

private val logger = KotlinLogging.logger {}

private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
/**
 * LLM features: each renders a [Prompt] template, calls the [AiClient] and decides what an empty
 * answer means (a fallback text or an error). Transport and API failures surface as
 * [UpstreamServiceException] (502).
 */
@Service
@Suppress("TooManyFunctions") // one per AI feature, plus prompt blocks and parsing
class AiService(
    private val aiClient: AiClient,
    private val promptTemplates: PromptTemplates,
) {
    // shortcut: per server and lost on restart; move to a table when deploys or a second server cost real money
    private val sharedAnswers: Cache<String, String> =
        Caffeine.newBuilder().maximumSize(MAX_SHARED_ANSWERS).expireAfterWrite(SHARED_ANSWER_TTL).build()

    data class DailyInsightContext(
        val stats: ProgressStatsDto,
        val userName: String?,
        val optimalStudyHour: Int?,
        val accuracyTrend: Float?,
        val topDifficultWord: String?,
        val primaryLanguage: String?,
        val sessionCompletionRate: Float?,
        val currentStreak: Int,
        /** ISO code of the language to write in; null for English. */
        val language: String? = null,
    )

    fun extractVocabularyFromImage(
        imageBase64: String,
        targetLanguage: String,
        extractWords: Boolean = true,
        extractSentences: Boolean = false
    ): String {
        // Base64 inflates by ~4/3.
        val estimatedSizeBytes = (imageBase64.length * 0.75).toInt()
        require(estimatedSizeBytes <= MAX_IMAGE_BYTES) { "Image too large. Maximum size is 5MB." }
        val targetLanguage = targetLanguage.asPromptLabel()
        logger.info { "[AI] Image extraction: size=~${estimatedSizeBytes / 1024}KB, language=$targetLanguage" }

        val (extractionType, extractionRule) = when {
            extractWords && extractSentences ->
                "both individual vocabulary words AND example sentences" to
                    "Extraction Rule: Extract BOTH individual words AND phrases"
            extractSentences ->
                "example sentences only" to "Extraction Rule: ONLY phrases\nSKIP: Individual words"
            else ->
                "individual vocabulary words only" to
                    "Extraction Rule: ONLY individual words or short phrases (2-3 words max)\n" +
                    "SKIP: Full sentences, long phrases, paragraphs"
        }
        val prompt = promptTemplates.render(
            Prompt.IMAGE_EXTRACTION,
            mapOf(
                "extractionType" to extractionType,
                "targetLanguage" to targetLanguage,
                "extractionRule" to extractionRule,
            ),
        )

        val text = aiClient.completeWithImage(imageBase64, prompt, AiOperation.IMAGE_EXTRACTION_TEXT)
            ?: throw UserFacingException("No response from AI. Please try again.")
        unusableExtraction(text)?.let { throw UserFacingException(it) }
        return text
    }

    /**
     * v2 photo extraction: the model answers JSON, which is validated here so clients receive clean,
     * de-duplicated items and never parse text. An image without vocabulary yields an empty list.
     * [preferences] narrow which items are read.
     */
    fun extractWordsFromImage(
        imageBase64: String,
        learningLanguage: String,
        nativeLanguage: String,
        includePhrases: Boolean = false,
        preferences: LearnerPreferences = LearnerPreferences(),
    ): List<ExtractedWordItem> {
        val estimatedSizeBytes = (imageBase64.length * 0.75).toInt()
        require(estimatedSizeBytes <= MAX_IMAGE_BYTES) { "Image too large. Maximum size is 5MB." }
        val learningLanguage = learningLanguage.asPromptLabel()
        val nativeLanguage = nativeLanguage.asPromptLabel()
        logger.info {
            "[AI] Word extraction v2: size=~${estimatedSizeBytes / 1024}KB, " +
                "learning=$learningLanguage, native=$nativeLanguage"
        }

        val prompt = promptTemplates.render(
            Prompt.IMAGE_EXTRACTION_V2,
            mapOf(
                "learningLanguage" to learningLanguage,
                "nativeLanguage" to nativeLanguage,
                "extractionRule" to if (includePhrases) {
                    "Extract individual words and short phrases (up to 6 words). Skip full paragraphs."
                } else {
                    "Extract individual words or short phrases of at most 3 words. Skip full sentences."
                },
                "focus" to preferences.focus.toPromptBlock(noteField = "\"note\""),
                "preferences" to photoPreferencesBlock(preferences),
            ),
        )
        val raw = aiClient.completeWithImage(imageBase64, prompt, AiOperation.IMAGE_EXTRACTION)
            ?: throw UserFacingException("No response from AI. Please try again.")
        val items = ExtractedWordsParser.parse(raw)
        return preferences.requestedItemCount?.let(items::take) ?: items
    }

    /** The learner request, and the item limit they named; the limit is also enforced on the answer. */
    private fun photoPreferencesBlock(preferences: LearnerPreferences): String = listOfNotNull(
        preferences.toPromptBlock().ifEmpty { null },
        preferences.requestedItemCount?.let { "Return at most $it items: the ones that best fit the learner request." },
    ).joinToString("\n\n")

    /** Why an extraction answer can't be imported, as a user-facing message; null when it can. */
    private fun unusableExtraction(text: String): String? = when {
        text.contains("ERROR:", ignoreCase = true) || text.contains("No vocabulary found", ignoreCase = true) ->
            "No vocabulary found in the image. Please use an image with visible text."
        !isValidVocabularyFormat(text) ->
            "Failed to extract valid vocabulary format. Please try a clearer image."
        else -> null
    }

    fun generateCelebrationInsight(stats: ProgressStatsDto, userName: String?, language: String? = null): String {
        val prompt = promptTemplates.render(
            Prompt.CELEBRATION_INSIGHT,
            mapOf(
                "userName" to (userName ?: "a learner"),
                "totalWords" to stats.totalWords,
                "masteredWords" to stats.level6Count,
            ),
        )
        return aiClient.complete(prompt + writeIn(language), AiOperation.CELEBRATION_INSIGHT)
            ?: "Great work today! 🎉 You're building something real."
    }

    fun generateDailyInsight(ctx: DailyInsightContext): String {
        val optionalStats = listOfNotNull(
            ctx.primaryLanguage?.let { "- Learning: $it" },
            ctx.topDifficultWord?.let { "- Most challenging word recently: \"$it\"" },
            ctx.accuracyTrend?.let { trend ->
                val dir = if (trend > 0) "improving (up ${trend.toInt()}%)" else "declining (down ${(-trend).toInt()}%)"
                "- Accuracy is $dir vs last week"
            },
            ctx.sessionCompletionRate?.let { rate -> "- Session completion: ${(rate * 100).toInt()}%" },
            ctx.optimalStudyHour?.let { hour -> "- They tend to study best around $hour:00" },
        )
        val prompt = promptTemplates.render(
            Prompt.DAILY_INSIGHT,
            mapOf(
                "userName" to (ctx.userName ?: "a learner"),
                "totalWords" to ctx.stats.totalWords,
                "masteredWords" to ctx.stats.level6Count,
                "dueCards" to ctx.stats.dueCards,
                "currentStreak" to ctx.currentStreak,
                "optionalStats" to optionalStats.joinToString("\n"),
            ),
        )
        return aiClient.complete(prompt + writeIn(ctx.language), AiOperation.DAILY_INSIGHT)
            .orFail(AiOperation.DAILY_INSIGHT)
    }

    private fun writeIn(language: String?): String =
        language?.let { "\nWrite it in the language with code \"$it\". Keep quoted words as they are." }.orEmpty()

    fun translateText(text: String, targetLanguage: String): String {
        val prompt = promptTemplates.render(
            Prompt.TRANSLATE,
            mapOf("targetLanguage" to targetLanguage.asPromptLabel(), "text" to text),
        )
        return completeShared(prompt, AiOperation.TRANSLATION)
            ?: throw UserFacingException("Translation failed. Please try again.")
    }

    /** For prompts that say nothing about who asks: the same prompt gets the stored answer. */
    private fun completeShared(prompt: String, operation: AiOperation): String? =
        // Not cache.get(key) { … }: that would hold a lock on the map for as long as the model takes
        sharedAnswers.getIfPresent(prompt)
            ?: aiClient.complete(prompt, operation)?.also { sharedAnswers.put(prompt, it) }

    /** A short example sentence using [word] in [language], with its [nativeLanguage] translation. */
    fun exampleSentence(
        word: String,
        meaning: String,
        language: String,
        nativeLanguage: String,
    ): ExampleSentenceResponse {
        val prompt = promptTemplates.render(
            Prompt.EXAMPLE_SENTENCE,
            mapOf(
                "word" to word.asPromptLabel(),
                "meaning" to meaning.asPromptLabel().ifEmpty { "unknown" },
                "language" to language.asPromptLabel(),
                "nativeLanguage" to nativeLanguage.asPromptLabel(),
            ),
        )
        val lines = completeShared(prompt, AiOperation.EXAMPLE_SENTENCE).orEmpty()
            .lines().map { it.trim().trim('"', '„', '“', '”', '«', '»') }.filter { it.isNotEmpty() }
        val sentence = lines.firstOrNull() ?: throw UserFacingException("No example this time. Please try again.")
        return ExampleSentenceResponse(sentence = sentence, translation = lines.getOrNull(1).orEmpty())
    }

    /**
     * Generates [count] vocabulary items in [targetLanguage] with [nativeLanguage] translations,
     * pitched at [currentLevel], plus some headroom so the caller can drop duplicates and still
     * reach [count]. [knownWords] are the learner's own, most recent first: the model is told to
     * leave out the first [MAX_KNOWN_WORDS_IN_PROMPT].
     */
    fun generateVocabularyFromPreferences(
        targetLanguage: String,
        currentLevel: String,
        nativeLanguage: String,
        interests: List<String> = emptyList(),
        preferences: LearnerPreferences = LearnerPreferences(),
        count: Int,
        knownWords: Set<String> = emptySet(),
    ): List<SuggestVocabularyItemResponse> {
        val requestedCount = count + maxOf(MIN_DEDUP_HEADROOM, count / DEDUP_HEADROOM_DIVISOR)
        logger.info {
            "Generating vocabulary: target=$targetLanguage, level=$currentLevel, native=$nativeLanguage, " +
                "itemsRequested=$requestedCount, interests=${interests.joinToString(limit = 5).ifEmpty { "none" }}, " +
                "focus=${preferences.focus}, guided=${preferences.isGuided}"
        }

        // An unknown level reads as beginner, which is what every request got before levels were spelled out
        val level = VocabularyLevel.fromLabel(currentLevel) ?: VocabularyLevel.BEGINNER
        val focusRequirements = if (preferences.isGuided) {
            "4. The learner request below comes first: choose vocabulary that fits it closely, even if " +
                "that means skipping the topic mix in rule 3, but keep to the level in rule 1."
        } else if (interests.isNotEmpty()) {
            "4. Prioritize vocabulary that is especially relevant to these interests: ${interests.joinToString()}.\n" +
                "5. Still include some general vocabulary at CEFR ${level.cefr} so the set feels balanced."
        } else {
            "4. Keep the set balanced across the topics in rule 3, always at CEFR ${level.cefr}."
        }
        val prompt = promptTemplates.render(
            Prompt.SUGGEST_VOCABULARY,
            mapOf(
                "requestedCount" to requestedCount,
                "targetLanguage" to targetLanguage,
                "currentLevel" to currentLevel,
                "cefr" to level.cefr,
                "levelGuidance" to level.guidance,
                "topicMix" to level.topicMix,
                "levelExample" to level.example,
                "nativeLanguage" to nativeLanguage,
                "interestsLine" to
                    if (interests.isEmpty()) "" else "- Their interests / focus areas: ${interests.joinToString()}",
                "focusRequirements" to focusRequirements,
                "focus" to preferences.focus.toPromptBlock(noteField = "optionalShortDescription"),
                "preferences" to preferences.toPromptBlock(),
                "knownWords" to knownWordsBlock(knownWords),
            ),
        )

        val raw = aiClient.complete(prompt, AiOperation.SUGGEST_VOCABULARY)
            ?: throw UserFacingException("No vocabulary generated. Please try again.")
        val items = parseSuggestVocabularyResponse(raw)
        if (items.size < count) {
            logger.warn { "AI returned only ${items.size} items; wanted $count (asked for $requestedCount)" }
        }
        logger.info { "Generated ${items.size} vocabulary items for $targetLanguage ($currentLevel)" }
        return items.take(requestedCount)
    }

    private fun knownWordsBlock(words: Set<String>): String {
        val labels = words.take(MAX_KNOWN_WORDS_IN_PROMPT).map { it.asPromptLabel() }.filter { it.isNotEmpty() }
        if (labels.isEmpty()) return ""
        return "The learner already has these words; do not include them:\n${labels.joinToString("; ")}"
    }

    private fun String?.orFail(operation: AiOperation): String =
        this ?: throw UpstreamServiceException("OpenRouter ${operation.tag} returned no text")

    // ── Parsing ──────────────────────────────────────────────────────────────────

    private fun parseSuggestVocabularyResponse(raw: String): List<SuggestVocabularyItemResponse> =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val parts = line.split(",", limit = 3)
                val originalWord = parts.getOrNull(0)?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val translation = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SuggestVocabularyItemResponse(
                    originalWord = originalWord,
                    translation = translation,
                    description = parts.getOrNull(2)?.trim().orEmpty(),
                )
            }
            .toList()

    private fun isValidVocabularyFormat(text: String): Boolean {
        if (text.isBlank() || !text.contains(",")) return false
        val entries = text.split(";")
        val validEntries = entries.count { VOCAB_ENTRY.matches(it.trim()) }
        return validEntries > 0 && validEntries.toFloat() / entries.size >= 0.5f
    }

    private companion object {
        /** Extra items asked of the model so dropping duplicates still leaves enough: 20%, at least 3. */
        const val MIN_DEDUP_HEADROOM = 3
        const val DEDUP_HEADROOM_DIVISOR = 5

        /** About 1,000 prompt tokens. Words past it are still dropped from the answer. */
        const val MAX_KNOWN_WORDS_IN_PROMPT = 200
        const val MAX_SHARED_ANSWERS = 10_000L
        val SHARED_ANSWER_TTL: Duration = Duration.ofDays(30)
        val VOCAB_ENTRY = Regex("^[^,]+,[^,]+(?:,[^,]*)?$")
    }
}
