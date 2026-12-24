package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.ai.instructions.UserInstruction
import com.alirezaiyan.vokab.server.study.ProgressStatsDto
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.NotNull

/** Language names and levels reach prompts (as [asPromptLabel]s); real ones are far shorter. */
const val MAX_LANGUAGE_LENGTH = 40

/** Most interests (topics) one request may carry, each at most [MAX_LANGUAGE_LENGTH] characters. */
const val MAX_INTERESTS = 10

/** Raw translate input; the controller then allows at most 200 characters after trimming. */
const val MAX_TRANSLATE_TEXT_LENGTH = 1000

/** A request the learner can steer: free quick picks plus their own (screened, guided-priced) words. */
interface GuidedAiRequest {
    val focus: VocabularyFocus?
    val instructions: String?
}

data class ExtractVocabularyRequest(
    @field:NotBlank(message = "Image data is required")
    val imageBase64: String,
    
    @field:NotBlank(message = "Target language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val targetLanguage: String,
    
    val extractWords: Boolean = true,
    val extractSentences: Boolean = false
)

data class GenerateInsightRequest(
    @field:NotNull(message = "Progress stats are required")
    val stats: ProgressStatsDto
)

data class VocabularyExtractionResponse(
    val extractedText: String,
    val wordCount: Int
)

data class InsightResponse(
    val insight: String,
    val generatedAt: String
)

data class TranslateTextRequest(
    @field:NotBlank(message = "Text is required")
    @field:Size(min = 1, max = MAX_TRANSLATE_TEXT_LENGTH)
    val text: String,
    
    @field:NotBlank(message = "Target language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val targetLanguage: String
)

data class TranslateTextResponse(
    val originalText: String,
    val translation: String
)

/** One saved word to write an example sentence for. */
data class ExampleSentenceRequest(
    @field:NotBlank(message = "Word is required")
    @field:Size(max = MAX_EXAMPLE_WORD_LENGTH)
    val word: String,
    @field:Size(max = MAX_EXAMPLE_WORD_LENGTH)
    val translation: String = "",
    @field:NotBlank(message = "Language is required")
    @field:Size(max = MAX_LANGUAGE_LENGTH)
    val language: String,
    @field:NotBlank(message = "Native language is required")
    @field:Size(max = MAX_LANGUAGE_LENGTH)
    val nativeLanguage: String,
)

data class ExampleSentenceResponse(val sentence: String, val translation: String)

const val MAX_EXAMPLE_WORD_LENGTH = 200

// --- Suggest vocabulary by language preferences ---

data class SuggestVocabularyRequest(
    @field:NotBlank(message = "Target language (language to learn) is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val targetLanguage: String,

    @field:NotBlank(message = "Current level in the target language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val currentLevel: String,

    @field:NotBlank(message = "Native or current language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val nativeLanguage: String,

    /** Optional focus topics; older clients omit it. */
    @field:Size(max = MAX_INTERESTS, message = "At most 10 interests")
    val interests: List<@Size(max = MAX_LANGUAGE_LENGTH) String> = emptyList(),

    /** ISO code of [targetLanguage] (e.g. "de"), used to skip words the user already has. */
    @field:Size(max = 8)
    val targetLanguageCode: String? = null,

    /** Quick picks; free. */
    @field:Valid
    override val focus: VocabularyFocus? = null,

    /** The learner's own words; screened by the instruction guard and charged as guided suggestions. */
    @field:Size(max = UserInstruction.MAX_LENGTH)
    override val instructions: String? = null,

    /** How many words the client asks for; a number in [instructions] wins. Older clients omit it. */
    @field:Min(1)
    @field:Max(MAX_SUGGESTION_COUNT)
    val count: Int? = null,
) : GuidedAiRequest

/** Above any configured `app.vocabulary.suggestion-count`, which is the real limit. */
const val MAX_SUGGESTION_COUNT = 100L

/**
 * Public onboarding preferences payload.
 *
 * This is used by the unauthenticated onboarding flow to generate
 * a first batch of vocabulary based on the learner profile and interests.
 */
data class OnboardingPreferencesRequest(
    @field:NotBlank(message = "Target language (language to learn) is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val targetLanguage: String,

    @field:NotBlank(message = "Native or current language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val nativeLanguage: String,

    @field:NotBlank(message = "Current level in the target language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val currentLevel: String,

    /**
     * Optional list of interests or topics (e.g., "travel", "business", "university")
     * that should guide the generated vocabulary set. Each one goes into the prompt, so both the
     * count and the length are bounded (same limits as [SuggestVocabularyRequest.interests]).
     */
    @field:Size(max = MAX_INTERESTS, message = "At most 10 interests")
    val interests: List<@Size(max = MAX_LANGUAGE_LENGTH) String> = emptyList()
)

/**
 * Single vocabulary item for display and optional import.
 * originalWord is in the target language; translation is in the user's native language.
 */
data class SuggestVocabularyItemResponse(
    val originalWord: String,
    val translation: String,
    val description: String = ""
)

data class SuggestVocabularyResponse(
    val targetLanguage: String,
    val nativeLanguage: String,
    val currentLevel: String,
    val items: List<SuggestVocabularyItemResponse>
)

/** v2 photo extraction: explicit language pair in, structured items out (no text format to parse). */
data class ExtractWordsRequest(
    @field:NotBlank(message = "Image data is required")
    val imageBase64: String,

    @field:NotBlank(message = "Learning language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val learningLanguage: String,

    @field:NotBlank(message = "Native language is required")
    @field:Size(min = 1, max = MAX_LANGUAGE_LENGTH)
    val nativeLanguage: String,

    /** Also return short phrases, not only single words. */
    val includePhrases: Boolean = false,

    /** Quick picks; free. */
    @field:Valid
    override val focus: VocabularyFocus? = null,

    /** The learner's own words; screened by the instruction guard and charged as a guided extraction. */
    @field:Size(max = UserInstruction.MAX_LENGTH)
    override val instructions: String? = null,
) : GuidedAiRequest

data class ExtractedWordItem(
    val term: String,
    val translation: String,
    val note: String = "",
)

data class ExtractWordsResponse(
    val items: List<ExtractedWordItem>,
)
