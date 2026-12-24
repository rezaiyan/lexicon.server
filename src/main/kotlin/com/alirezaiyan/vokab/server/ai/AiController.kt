package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.ai.instructions.InstructionGuard
import com.alirezaiyan.vokab.server.ai.instructions.InstructionScope
import com.alirezaiyan.vokab.server.ai.instructions.UserInstruction
import com.alirezaiyan.vokab.server.credits.CreditAction
import com.alirezaiyan.vokab.server.credits.CreditCharger
import com.alirezaiyan.vokab.server.credits.PaidCall
import com.alirezaiyan.vokab.server.credits.PaidRequests
import com.alirezaiyan.vokab.server.credits.once
import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.RateLimitConfig
import com.alirezaiyan.vokab.server.shared.consumeOrThrow
import com.alirezaiyan.vokab.server.shared.ApiResponse
import io.github.bucket4j.Bucket
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*

private val logger = KotlinLogging.logger {}

/**
 * AI features. Photo extraction, suggestions and translation spend credits (402
 * `INSUFFICIENT_CREDITS` when short; refunded when the call fails or yields nothing). The daily
 * insight is free for everyone: one cached generation per user per day. Rate limits apply to all.
 *
 * A paid call sent again with the same `Idempotency-Key` gets the first one's answer without a new charge
 * (see [PaidRequests]).
 */
@RestController
@RequestMapping("/api/v1/ai")
class AiController(
    private val aiService: AiService,
    private val rateLimitConfig: RateLimitConfig,
    private val appProperties: AppProperties,
    private val dailyInsightService: DailyInsightService,
    private val vocabularySuggestionService: VocabularySuggestionService,
    private val creditCharger: CreditCharger,
    private val paidRequests: PaidRequests,
    private val instructionGuard: InstructionGuard,
) {
    
    @PostMapping("/extract-vocabulary")
    fun extractVocabulary(
        @AuthenticationPrincipal user: AuthUser,
        @RequestHeader(PaidRequests.HEADER, required = false) idempotencyKey: String? = null,
        @Valid @RequestBody request: ExtractVocabularyRequest,
    ): ResponseEntity<ApiResponse<VocabularyExtractionResponse>> {
        logger.info { "userId=${user.id} requesting vocabulary extraction" }

        consumeRateLimit(user, rateLimitConfig.getImageProcessingBucket(user.id.toString()), "image processing")

        val extractedText = paidRequests.once(PaidCall(user.id, idempotencyKey, "extract-vocabulary"), request) {
            creditCharger.charge(user.id, CreditAction.PHOTO_EXTRACTION, refundIf = String::isBlank) {
                aiService.extractVocabularyFromImage(
                    imageBase64 = request.imageBase64,
                    targetLanguage = request.targetLanguage,
                    extractWords = request.extractWords,
                    extractSentences = request.extractSentences
                )
            }
        }

        val wordCount = extractedText.split(";").size
        logger.info { "Vocabulary extraction successful for userId=${user.id}: $wordCount words" }

        return ResponseEntity.ok(ApiResponse(success = true, data = VocabularyExtractionResponse(
            extractedText = extractedText,
            wordCount = wordCount
        )))
    }
    
    /** v2 photo extraction: explicit language pair, structured items (see [AiService.extractWordsFromImage]). */
    @PostMapping("/extract-words")
    fun extractWords(
        @AuthenticationPrincipal user: AuthUser,
        @RequestHeader(PaidRequests.HEADER, required = false) idempotencyKey: String? = null,
        @Valid @RequestBody request: ExtractWordsRequest,
    ): ResponseEntity<ApiResponse<ExtractWordsResponse>> {
        logger.info { "userId=${user.id} requesting word extraction (v2)" }

        consumeRateLimit(user, rateLimitConfig.getImageProcessingBucket(user.id.toString()), "image processing")

        val response = paidRequests.once(PaidCall(user.id, idempotencyKey, "extract-words"), request) {
            val scope = InstructionScope.PHOTO_EXTRACTION
            val preferences = learnerPreferences(user, request, scope, request.learningLanguage, request.nativeLanguage)

            val action = scope.creditAction(preferences.isGuided)
            // Nothing recognised is refunded: the user got nothing for the credits
            val found = creditCharger.charge(user.id, action, refundIf = { it.isEmpty() }) {
                aiService.extractWordsFromImage(
                    imageBase64 = request.imageBase64,
                    learningLanguage = request.learningLanguage,
                    nativeLanguage = request.nativeLanguage,
                    includePhrases = request.includePhrases,
                    preferences = preferences,
                )
            }
            ExtractWordsResponse(found)
        }
        logger.info { "Word extraction (v2) for userId=${user.id}: ${response.items.size} items" }
        return ResponseEntity.ok(ApiResponse(success = true, data = response))
    }

    @GetMapping("/generate-insight")
    fun generateInsight(
        @AuthenticationPrincipal user: AuthUser
    ): ResponseEntity<ApiResponse<InsightResponse>> {
        logger.info { "userId=${user.id} requesting daily insight (fallback)" }

        consumeRateLimit(user, rateLimitConfig.getAiBucket(user.id.toString()), "AI insight")

        val insight = dailyInsightService.getOrGenerateTodaysInsight(user.id)
        return ResponseEntity.ok(ApiResponse(success = true, data = InsightResponse(
            insight = insight.text,
            generatedAt = insight.generatedAt.toString()
        )))
    }
    
    @PostMapping("/translate-text")
    fun translateText(
        @AuthenticationPrincipal user: AuthUser,
        @RequestHeader(PaidRequests.HEADER, required = false) idempotencyKey: String? = null,
        @Valid @RequestBody request: TranslateTextRequest,
    ): ResponseEntity<ApiResponse<TranslateTextResponse>> {
        logger.info { "userId=${user.id} requesting text translation" }

        val text = request.text.trim()

        if (text.isEmpty() || text.isBlank()) {
            return ResponseEntity.badRequest()
                .body(ApiResponse(success = false, message = "Text cannot be empty"))
        }

        if (text.length > 200) {
            return ResponseEntity.badRequest()
                .body(ApiResponse(success = false, message = "Text cannot exceed 200 characters"))
        }

        val lineCount = text.split("\n").size
        if (lineCount > 2) {
            return ResponseEntity.badRequest()
                .body(ApiResponse(success = false, message = "Text cannot exceed 2 lines"))
        }

        consumeRateLimit(user, rateLimitConfig.getAiBucket(user.id.toString()), "text translation")

        val translation = paidRequests.once(PaidCall(user.id, idempotencyKey, "translate-text"), request) {
            creditCharger.charge(user.id, CreditAction.TEXT_TRANSLATION, refundIf = String::isBlank) {
                aiService.translateText(
                    text = text,
                    targetLanguage = request.targetLanguage
                )
            }
        }

        return ResponseEntity.ok(ApiResponse(success = true, data = TranslateTextResponse(
            originalText = text,
            translation = translation
        )))
    }
    
    @PostMapping("/example-sentence")
    fun exampleSentence(
        @AuthenticationPrincipal user: AuthUser,
        @RequestHeader(PaidRequests.HEADER, required = false) idempotencyKey: String? = null,
        @Valid @RequestBody request: ExampleSentenceRequest,
    ): ResponseEntity<ApiResponse<ExampleSentenceResponse>> {
        consumeRateLimit(user, rateLimitConfig.getAiBucket(user.id.toString()), "example sentence")
        val example = paidRequests.once(PaidCall(user.id, idempotencyKey, "example-sentence"), request) {
            creditCharger.charge(user.id, CreditAction.EXAMPLE_SENTENCE) {
                aiService.exampleSentence(request.word, request.translation, request.language, request.nativeLanguage)
            }
        }
        return ResponseEntity.ok(ApiResponse(success = true, data = example))
    }

    @PostMapping("/suggest-vocabulary")
    fun suggestVocabulary(
        @AuthenticationPrincipal user: AuthUser,
        @RequestHeader(PaidRequests.HEADER, required = false) idempotencyKey: String? = null,
        @Valid @RequestBody request: SuggestVocabularyRequest,
    ): ResponseEntity<ApiResponse<SuggestVocabularyResponse>> {
        logger.info { "userId=${user.id} requesting suggested vocabulary: target=${request.targetLanguage}, level=${request.currentLevel}, native=${request.nativeLanguage}" }

        consumeRateLimit(user, rateLimitConfig.getAiBucket(user.id.toString()), "suggest-vocabulary")

        val response = paidRequests.once(PaidCall(user.id, idempotencyKey, "suggest-vocabulary"), request) {
            val scope = InstructionScope.VOCABULARY_SUGGESTION
            val preferences = learnerPreferences(user, request, scope, request.targetLanguage, request.nativeLanguage)

            val action = scope.creditAction(preferences.isGuided)
            val requested = vocabularySuggestionService.requestedCount(preferences, request.count)
            creditCharger.charge(
                user.id, action, refundIf = { vocabularySuggestionService.isShort(it.items.size, requested) },
            ) {
                vocabularySuggestionService.suggestForUser(
                    userId = user.id,
                    targetLanguage = request.targetLanguage,
                    currentLevel = request.currentLevel,
                    nativeLanguage = request.nativeLanguage,
                    interests = request.interests,
                    targetLanguageCode = request.targetLanguageCode,
                    preferences = preferences,
                    count = request.count,
                )
            }
        }
        return ResponseEntity.ok(ApiResponse(success = true, data = response))
    }

    @GetMapping("/health")
    fun healthCheck(@AuthenticationPrincipal user: AuthUser): ResponseEntity<ApiResponse<Map<String, String>>> {
        return ResponseEntity.ok(
            ApiResponse(
                success = true, 
                data = mapOf(
                    "service" to "AI Service",
                    "status" to "operational",
                    "model" to appProperties.openrouter.model
                )
            )
        )
    }

    /**
     * What the learner asked for. Their own words are screened before anything is charged, and only
     * for a user who can afford the guided price: refusals cost nothing, and a user who can't pay
     * never triggers a judge call.
     */
    private fun learnerPreferences(
        user: AuthUser,
        request: GuidedAiRequest,
        scope: InstructionScope,
        learningLanguage: String,
        nativeLanguage: String,
    ): LearnerPreferences {
        val focus = request.focus ?: VocabularyFocus()
        val instruction = UserInstruction.of(request.instructions) ?: return LearnerPreferences(focus)
        creditCharger.requireAffordable(user.id, scope.creditAction(guided = true))
        val screened = instructionGuard.screen(user.id, instruction, scope, learningLanguage, nativeLanguage)
        return LearnerPreferences(focus, screened)
    }

    /** Takes one token from [bucket], or rejects the call with a 429 and Retry-After. */
    private fun consumeRateLimit(user: AuthUser, bucket: Bucket, endpoint: String) {
        bucket.consumeOrThrow { logger.warn { "Rate limit exceeded for userId=${user.id} on $endpoint" } }
    }
}
