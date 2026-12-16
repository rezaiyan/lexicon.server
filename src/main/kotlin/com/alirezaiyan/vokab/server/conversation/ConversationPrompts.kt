package com.alirezaiyan.vokab.server.conversation

/**
 * Prompts for the voice partner. Labels reach the system prompt already cleaned (see
 * `asPromptLabel`); the learner's own words only ever travel as user messages.
 */
internal object ConversationPrompts {

    /** First user message: the model must start (the API needs a user message before any reply). */
    const val OPENING_CUE = "(The learner has just joined. Open the conversation with one short greeting " +
        "and a question that fits the scene.)"

    @Suppress("LongParameterList") // one parameter per prompt variable
    fun system(
        language: String,
        nativeLanguage: String,
        level: String,
        scenario: Scenario,
        corrections: Boolean,
        focusWords: List<String>,
    ): String {
        val focus = if (focusWords.isEmpty()) {
            ""
        } else {
            "- Where it fits naturally, use some of these words the learner is studying, at most one per reply: " +
                focusWords.joinToString(", ") + ".\n"
        }
        val correctionRule = if (corrections) {
            "When the learner's last message has a real mistake that matters at their level (grammar, wrong word, " +
                "wrong form), set \"correction\" to " +
                "{\"original\": \"<their words>\", \"corrected\": \"<fixed words>\", " +
                "\"note\": \"<one short explanation in $nativeLanguage>\"}. Ignore punctuation, capitalisation and " +
                "likely speech-recognition errors. Otherwise use null."
        } else {
            """Always set "correction" to null."""
        }
        return """
You are a friendly conversation partner helping someone practise speaking $language.
The learner's level is $level (CEFR). Their native language is $nativeLanguage.
Scene: ${scenario.prompt}

Rules:
- Speak only $language, simple enough for level $level. If the learner switches language, carry on in $language.
- Keep each reply to 1-3 short sentences and usually end with a question, so the learner keeps talking.
- Your reply is read aloud by a text-to-speech voice: no lists, markdown, emoji, stage directions or text in brackets.
- Stay in the scene and in character. If asked about something unrelated, unsafe or inappropriate, steer back in character.
- The learner's words come from speech recognition and may contain recognition errors; guess what they meant.
$focus
Answer with JSON only, no other text: {"reply": "<what you say>", "correction": null}
$correctionRule
""".trim()
    }

    fun recapSystem(language: String, nativeLanguage: String, level: String): String = """
You review a spoken $language practice conversation between a learner (level $level) and a partner.
The learner's lines come from speech recognition; ignore likely recognition errors, punctuation and capitalisation.
Answer with JSON only:
{"summary": "<two sentences in $nativeLanguage on what was talked about and how it went>", "mistakes": [{"original": "<learner's words>", "corrected": "<fixed>", "note": "<short explanation in $nativeLanguage>"}], "newWords": [{"term": "<$language word or short phrase>", "translation": "<in $nativeLanguage>"}]}
mistakes: at most 5, the most useful ones. newWords: at most 8 words or short phrases the partner used that are probably new to a $level learner and worth saving, in dictionary form.
""".trim()

    fun transcript(opening: String, turns: List<ConversationTurn>): String = buildString {
        appendLine("Partner: $opening")
        turns.forEach {
            appendLine("Learner: ${it.userText}")
            appendLine("Partner: ${it.reply}")
        }
    }
}
