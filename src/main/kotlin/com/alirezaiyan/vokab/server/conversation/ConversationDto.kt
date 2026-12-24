package com.alirezaiyan.vokab.server.conversation

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

private const val MAX_CLIENT_ID = 64
private const val MAX_LANGUAGE = 16
private const val MAX_LEVEL = 8

/** Longest learner utterance accepted, in characters: the app listens for up to about a minute per turn. */
const val MAX_UTTERANCE_LENGTH = 2000

/** Longest remembered fact or mistake pattern, in characters. */
private const val MAX_MEMORY_LINE = 500

/** A scene for the conversation; [prompt] describes it to the model. Names are part of the API. */
enum class Scenario(val prompt: String) {
    FREE_TALK("A relaxed chat about everyday life, the learner's day, hobbies and plans."),
    CAFE("You are a waiter or waitress in a café; the learner is a customer ordering food and drinks."),
    TRAVEL("You work at a train station information desk; the learner is a traveller asking for help."),
    SHOPPING("You are a shop assistant in a clothes shop; the learner is a customer."),
    DOCTOR("You are a friendly doctor; the learner is a patient describing a mild illness."),
    JOB_INTERVIEW("You are interviewing the learner for a job they want; keep it encouraging."),
    SMALL_TALK("You just met the learner at a party; make small talk and get to know each other."),
}

data class ConversationOptionsDto(
    val corrections: Boolean = true,
    val dueWords: Boolean = true,
    val recap: Boolean = true,
)

data class StartConversationRequest(
    @field:NotBlank @field:Size(max = MAX_CLIENT_ID)
    val clientSessionId: String,
    @field:NotBlank @field:Size(max = MAX_LANGUAGE)
    val language: String,
    @field:NotBlank @field:Size(max = MAX_LANGUAGE)
    val nativeLanguage: String,
    @field:Size(max = MAX_LEVEL)
    val level: String? = null,
    val scenario: Scenario = Scenario.FREE_TALK,
    @field:Valid
    val options: ConversationOptionsDto = ConversationOptionsDto(),
)

data class ConversationTurnRequest(
    @field:NotBlank @field:Size(max = MAX_CLIENT_ID)
    val clientTurnId: String,
    @field:NotBlank @field:Size(max = MAX_UTTERANCE_LENGTH)
    val text: String,
    /** The learner agreed to pay for another block when this turn needs one. */
    val extendBlock: Boolean = false,
)

/** [spoken]: the partner also corrected it out loud; otherwise it is only shown on screen. */
data class CorrectionDto(val original: String, val corrected: String, val note: String, val spoken: Boolean = false)

/** [turnsLeft]: paid turns left after this one; set on turn replies only. */
data class PartnerReplyDto(val reply: String, val correction: CorrectionDto? = null, val turnsLeft: Int? = null)

data class StartConversationResponse(
    val sessionId: Long,
    val opening: PartnerReplyDto,
    val focusWords: List<String>,
    val turnsLeft: Int,
)

/** One finished exchange of an [OpenConversationDto]. */
data class PastTurnDto(val text: String, val reply: String, val correction: CorrectionDto?)

/** A conversation that can still be continued, with everything the app needs to show it again. */
data class OpenConversationDto(
    val sessionId: Long,
    val language: String,
    val nativeLanguage: String,
    val level: String,
    val scenario: Scenario,
    val options: ConversationOptionsDto,
    val opening: String,
    val focusWords: List<String>,
    val turnsLeft: Int,
    val turns: List<PastTurnDto>,
)

/** [conversation] is null when nothing was left open. */
data class CurrentConversationResponse(val conversation: OpenConversationDto?)

data class RecapWordDto(val term: String, val translation: String)

data class RecapDto(
    val summary: String,
    val mistakes: List<CorrectionDto>,
    val newWords: List<RecapWordDto>,
)

data class EndConversationResponse(val recap: RecapDto?)

data class MistakePatternDto(val pattern: String, val example: String, val count: Int)

/** What the partner remembers about the learner in one language. */
data class LearnerMemoryDto(
    val language: String,
    val level: String?,
    val facts: List<String>,
    val patterns: List<MistakePatternDto>,
    val nextFocus: String?,
    val sessions: Int,
    /** The learner has never had a conversation, so the first one is free. Not per language. */
    val firstConversationFree: Boolean = false,
)

/** Removes one remembered fact and/or one mistake pattern. */
data class ForgetMemoryRequest(
    @field:NotBlank @field:Size(max = MAX_LANGUAGE)
    val language: String,
    @field:Size(max = MAX_MEMORY_LINE)
    val fact: String? = null,
    @field:Size(max = MAX_MEMORY_LINE)
    val pattern: String? = null,
)
