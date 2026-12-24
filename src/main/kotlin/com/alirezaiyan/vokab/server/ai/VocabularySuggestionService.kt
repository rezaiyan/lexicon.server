package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import com.alirezaiyan.vokab.server.words.WordService
import java.time.Duration

private val logger = KotlinLogging.logger {}

/**
 * AI vocabulary suggestions: as many as the learner asked for, otherwise
 * `app.vocabulary.suggestion-count`, which is also the most a request can get.
 *
 * The model returns extra items (see [AiService.generateVocabularyFromPreferences]) so
 * that duplicates can be dropped and the list still reaches the count.
 */
@Service
class VocabularySuggestionService(
    private val aiService: AiService,
    private val wordService: WordService,
    private val appProperties: AppProperties,
) {

    private data class OnboardingKey(
        val target: String,
        val level: String,
        val native: String,
        val interests: Set<String>,
    )

    /** Nothing here is personal, so everyone who picks the same options gets the same list. */
    // shortcut: per server and lost on restart; move to a table when deploys or a second server cost real money
    private val onboardingLists: Cache<OnboardingKey, SuggestVocabularyResponse> =
        Caffeine.newBuilder().maximumSize(MAX_ONBOARDING_LISTS).expireAfterWrite(ONBOARDING_LIST_TTL).build()

    /** The stored list for these options, if someone picked them before; costs no model call. */
    fun storedForOnboarding(
        targetLanguage: String,
        currentLevel: String,
        nativeLanguage: String,
        interests: List<String>,
    ): SuggestVocabularyResponse? =
        onboardingLists.getIfPresent(onboardingKey(targetLanguage, currentLevel, nativeLanguage, interests))

    private fun onboardingKey(target: String, level: String, native: String, interests: List<String>) = OnboardingKey(
        target.asPromptLabel().lowercase(),
        level.asPromptLabel().lowercase(),
        native.asPromptLabel().lowercase(),
        interests.toPromptLabels().map { it.lowercase() }.toSet(),
    )

    /** Onboarding: no account yet, so only duplicates inside the AI response are removed. */
    fun suggestForOnboarding(
        targetLanguage: String,
        currentLevel: String,
        nativeLanguage: String,
        interests: List<String>,
    ): SuggestVocabularyResponse = suggest(
        targetLanguage = targetLanguage.asPromptLabel(),
        currentLevel = currentLevel.asPromptLabel(),
        nativeLanguage = nativeLanguage.asPromptLabel(),
        interests = interests.toPromptLabels(),
        existingKeys = emptySet(),
    ).also {
        if (!isShort(it.items.size, requestedCount())) {
            onboardingLists.put(onboardingKey(targetLanguage, currentLevel, nativeLanguage, interests), it)
        }
    }

    /** The learner's own number wins over the client's, up to the configured maximum. */
    fun requestedCount(preferences: LearnerPreferences = LearnerPreferences(), count: Int? = null): Int {
        val maxCount = appProperties.vocabulary.suggestionCount
        return (preferences.requestedItemCount ?: count ?: maxCount).coerceAtMost(maxCount)
    }

    /** Fewer than half of what was asked for: not worth paying for, or showing to the next learner. */
    fun isShort(received: Int, requested: Int): Boolean = received * 2 < requested

    /**
     * Signed-in user: also drops words the user already has. Words store language codes ("de") while
     * prompts use names ("German"), so [targetLanguageCode] is used for that lookup when given.
     */
    @Suppress("LongParameterList") // what the app sends for one suggestion
    fun suggestForUser(
        userId: Long,
        targetLanguage: String,
        currentLevel: String,
        nativeLanguage: String,
        interests: List<String> = emptyList(),
        targetLanguageCode: String? = null,
        preferences: LearnerPreferences = LearnerPreferences(),
        count: Int? = null,
    ): SuggestVocabularyResponse {
        val target = targetLanguage.asPromptLabel()
        return suggest(
            targetLanguage = target,
            currentLevel = currentLevel.asPromptLabel(),
            nativeLanguage = nativeLanguage.asPromptLabel(),
            interests = interests.toPromptLabels(),
            existingKeys = wordService.getExistingTermKeys(userId, targetLanguageCode?.trim() ?: target),
            preferences = preferences,
            count = count,
        )
    }

    private fun suggest(
        targetLanguage: String,
        currentLevel: String,
        nativeLanguage: String,
        interests: List<String>,
        existingKeys: Set<String>,
        preferences: LearnerPreferences = LearnerPreferences(),
        count: Int? = null,
    ): SuggestVocabularyResponse {
        val targetCount = requestedCount(preferences, count)
        val rawItems = aiService.generateVocabularyFromPreferences(
            targetLanguage = targetLanguage,
            currentLevel = currentLevel,
            nativeLanguage = nativeLanguage,
            interests = interests,
            preferences = preferences,
            count = targetCount,
            knownWords = existingKeys,
        )

        val items = uniqueNewItems(rawItems, existingKeys).take(targetCount)
        logger.info {
            "Vocabulary suggestions: raw=${rawItems.size}, existing=${existingKeys.size}, " +
                "returned=${items.size}, targetCount=$targetCount"
        }

        return SuggestVocabularyResponse(
            targetLanguage = targetLanguage,
            nativeLanguage = nativeLanguage,
            currentLevel = currentLevel,
            items = items,
        )
    }

    /** Client-supplied topics end up in the prompt, so they get the same treatment as language names. */
    private fun List<String>.toPromptLabels(): List<String> =
        take(MAX_INTERESTS).map { it.asPromptLabel() }.filter { it.isNotBlank() }

    /** Items with a non-blank word not in [existingKeys], first occurrence only (case-insensitive). */
    private fun uniqueNewItems(
        items: List<SuggestVocabularyItemResponse>,
        existingKeys: Set<String>,
    ): List<SuggestVocabularyItemResponse> {
        val seen = mutableSetOf<String>()
        return items.filter { item ->
            val key = item.originalWord.trim().lowercase()
            key.isNotBlank() && key !in existingKeys && seen.add(key)
        }
    }

    private companion object {
        const val MAX_ONBOARDING_LISTS = 1_000L
        val ONBOARDING_LIST_TTL: Duration = Duration.ofDays(30)
    }
}
