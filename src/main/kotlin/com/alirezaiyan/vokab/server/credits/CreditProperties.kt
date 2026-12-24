package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.subscription.AccessLevel
import org.springframework.beans.factory.InitializingBean
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * The credit economy, tunable per environment without a client release: the client reads costs
 * and allowances from `GET /api/v1/credits`. An action costing 0 is free and leaves no ledger row; an
 * action without a price stops the server from starting, so a new one can't be given away by accident.
 */
@ConfigurationProperties(prefix = "app.credits")
data class CreditProperties(
    /** One-time bonus on wallet creation (new and existing users alike). Never expires. */
    var signupBonus: Int = 15,
    var freeMonthlyAllowance: Int = 5,
    var trialMonthlyAllowance: Int = 30,
    var premiumMonthlyAllowance: Int = 300,
    /** Bonus credits for a day with a finished review round; 0 switches it off. */
    var studyReward: Int = 1,
    /** Most credits studying earns in a calendar month. */
    var studyRewardMonthlyLimit: Int = 12,
    var costs: Map<CreditAction, Int> = mapOf(
        CreditAction.PHOTO_EXTRACTION to 4,
        CreditAction.PHOTO_EXTRACTION_GUIDED to 4,
        CreditAction.AI_SUGGESTION to 3,
        CreditAction.AI_SUGGESTION_GUIDED to 3,
        CreditAction.TEXT_TRANSLATION to 1,
        CreditAction.CONVERSATION_BLOCK to 10,
        CreditAction.EXAMPLE_SENTENCE to 1,
    ),
) : InitializingBean {
    fun allowanceFor(level: AccessLevel): Int = when (level) {
        AccessLevel.FREE -> freeMonthlyAllowance
        AccessLevel.TRIAL -> trialMonthlyAllowance
        AccessLevel.PREMIUM -> premiumMonthlyAllowance
    }

    fun costOf(action: CreditAction): Int = costs[action] ?: 0

    /** Runs once the settings are bound, before anything can be spent. */
    override fun afterPropertiesSet() {
        val unpriced = CreditAction.entries - costs.keys
        check(unpriced.isEmpty()) { "app.credits.costs has no price for $unpriced (use 0 for a free action)" }
        check(costs.values.all { it >= 0 }) { "app.credits.costs must not be negative: $costs" }
        val grants = listOf(signupBonus, freeMonthlyAllowance, trialMonthlyAllowance, premiumMonthlyAllowance)
        check(grants.all { it >= 0 }) { "app.credits allowances and bonus must not be negative" }
        check(studyReward >= 0 && studyRewardMonthlyLimit >= 0) { "app.credits study reward must not be negative" }
    }
}

/** Something that spends credits. Names are part of the API contract (cost map keys). */
enum class CreditAction {
    PHOTO_EXTRACTION,
    AI_SUGGESTION,
    TEXT_TRANSLATION,

    /** Photo extraction with the learner's own instructions; same price, its own ledger label. */
    PHOTO_EXTRACTION_GUIDED,

    /** AI suggestions with the learner's own instructions; same price, its own ledger label. */
    AI_SUGGESTION_GUIDED,

    /** A block of voice-conversation turns (start, or "keep talking"); the recap is included. */
    CONVERSATION_BLOCK,

    /** One example sentence (and its translation) for a saved word. */
    EXAMPLE_SENTENCE,
}
