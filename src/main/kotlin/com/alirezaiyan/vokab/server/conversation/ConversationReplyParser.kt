package com.alirezaiyan.vokab.server.conversation

import io.github.oshai.kotlinlogging.KotlinLogging
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.module.kotlin.jacksonMapperBuilder

private val logger = KotlinLogging.logger {}

internal val conversationMapper = jacksonMapperBuilder()
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .build()

private const val MAX_FIELD = 400

/** Generous: a cut reply is spoken with its last sentence broken off. The model's token cap is the real limit. */
private const val MAX_REPLY = 1500
private const val MAX_MISTAKES = 5
private const val MAX_NEW_WORDS = 8
private const val MAX_FACTS = 12
private const val MAX_PATTERN_NAME = 80
private val CEFR_LEVELS = setOf("A1", "A2", "B1", "B2", "C1", "C2")

private data class RawCorrection(
    val original: String? = null,
    val corrected: String? = null,
    val note: String? = null,
    val spoken: Boolean? = null,
)

private data class RawReply(
    val heard: String? = null,
    val reply: String? = null,
    val correction: RawCorrection? = null,
)

private data class RawWord(val term: String? = null, val translation: String? = null)

private data class RawMistake(val pattern: String? = null, val example: String? = null, val times: Int? = null)

private data class RawRecap(
    val summary: String? = null,
    val mistakes: List<RawCorrection>? = null,
    val newWords: List<RawWord>? = null,
    val facts: List<String?>? = null,
    val wrongPatterns: List<RawMistake>? = null,
    val rightPatterns: List<String?>? = null,
    val level: String? = null,
    val nextFocus: String? = null,
)

/** The end-of-session review: the learner's recap and what the partner should remember. */
data class SessionReview(val recap: RecapDto?, val lessons: SessionLessons)

/** Markdown bold keeps its words; it must be unwrapped before `*action*` stage directions are removed. */
private val BOLD = Regex("""\*\*([^*]+)\*\*""")

/** Brackets, asterisk actions and markdown the TTS voice would otherwise read out loud. */
private val STAGE_DIRECTIONS = Regex("""\([^)]*\)|\[[^]]*]|\*[^*]+\*""")
private val MARKDOWN = Regex("""[*_#`~>|]""")
private val WHITESPACE = Regex("""\s+""")
private val REPLY_FIELD = Regex(""""reply"\s*:\s*"((?:[^"\\]|\\.)*)"""")
private val LOOKS_LIKE_JSON = Regex("""[{}]|"\w+"\s*:""")

/**
 * Reads the model's answers leniently: JSON possibly wrapped in prose or a code fence, or plain text.
 * Everything returned is cleaned for speech and bounded in length.
 */
internal object ConversationReplyParser {

    /** The partner's reply; null when nothing speakable is left. */
    fun parseReply(raw: String): PartnerReplyDto? {
        val parsed = readJson(raw, RawReply::class.java)
        // Broken JSON (e.g. `"corrected": "a" or "b"`): salvage the reply, never speak the JSON itself.
        val reply = parsed?.reply ?: REPLY_FIELD.find(raw)?.groupValues?.get(1)?.replace("\\\"", "\"")
            ?: raw.takeUnless { LOOKS_LIKE_JSON.containsMatchIn(it) }.orEmpty()
        val text = speakable(reply)
        if (text.isEmpty()) return null
        // A "correction" that only gives back what they really said blames the learner for speech recognition
        val heard = parsed?.heard.orEmpty().normalized()
        val correction = parsed?.correction?.clean()?.takeUnless { it.corrected.normalized() in heard }
        return PartnerReplyDto(reply = text, correction = correction)
    }

    fun parseRecap(raw: String): RecapDto? = parseReview(raw)?.recap

    fun parseReview(raw: String): SessionReview? {
        val parsed = readJson(raw, RawRecap::class.java) ?: return null
        val recap = recapOf(parsed)
        val wrong = parsed.wrongPatterns.orEmpty().mapNotNull { m ->
            val pattern = m.pattern.orEmpty().trim().take(MAX_FIELD)
            val example = m.example.orEmpty().trim().take(MAX_FIELD)
            if (pattern.isEmpty()) null else SessionMistake(pattern, example, m.times ?: 1)
        }
        val lessons = SessionLessons(
            facts = parsed.facts.orEmpty().mapNotNull { it.cleanLine() }.take(MAX_FACTS),
            // The model sometimes lists mistakes but forgets the patterns: remember those mistakes anyway.
            wrong = wrong.ifEmpty { recap?.mistakes.orEmpty().map { it.asMistake() } },
            right = parsed.rightPatterns.orEmpty().mapNotNull { it.cleanLine() },
            level = parsed.level?.trim()?.uppercase()?.takeIf { it in CEFR_LEVELS },
            nextFocus = parsed.nextFocus.cleanLine(),
        )
        return SessionReview(recap, lessons)
    }

    /** A recap mistake as a pattern: the note's first sentence names the rule. */
    private fun CorrectionDto.asMistake(): SessionMistake {
        val rule = note.substringBefore(". ").trim().trimEnd('.').ifEmpty { corrected }.take(MAX_PATTERN_NAME)
        return SessionMistake(rule, "$original -> $corrected".take(MAX_FIELD), 1)
    }

    private fun recapOf(parsed: RawRecap): RecapDto? {
        val summary = parsed.summary.orEmpty().trim().take(MAX_FIELD * 2)
        val mistakes = parsed.mistakes.orEmpty().mapNotNull { it.clean() }.take(MAX_MISTAKES)
        val seen = mutableSetOf<String>()
        val words = parsed.newWords.orEmpty()
            .mapNotNull { w ->
                val term = w.term.orEmpty().trim().take(MAX_FIELD)
                val translation = w.translation.orEmpty().trim().take(MAX_FIELD)
                if (term.isEmpty() || translation.isEmpty()) null else RecapWordDto(term, translation)
            }
            .filter { seen.add(it.term.lowercase()) }
            .take(MAX_NEW_WORDS)
        if (summary.isEmpty() && mistakes.isEmpty() && words.isEmpty()) return null
        return RecapDto(summary = summary, mistakes = mistakes, newWords = words)
    }

    /** Drops stage directions, markdown and emoji; collapses whitespace. */
    fun speakable(text: String): String =
        text.replace(BOLD, "$1")
            .replace(STAGE_DIRECTIONS, " ")
            .replace(MARKDOWN, "")
            .filterNot { Character.getType(it) == Character.OTHER_SYMBOL.toInt() || it.isSurrogate() }
            .replace(WHITESPACE, " ")
            .trim()
            .take(MAX_REPLY)

    private fun String?.cleanLine(): String? = this?.trim()?.take(MAX_FIELD)?.ifEmpty { null }

    private fun RawCorrection.clean(): CorrectionDto? {
        val o = original.orEmpty().trim().take(MAX_FIELD)
        val c = corrected.orEmpty().trim().take(MAX_FIELD)
        if (o.isEmpty() || c.isEmpty() || o.equals(c, ignoreCase = true)) return null
        return CorrectionDto(o, c, note.orEmpty().trim().take(MAX_FIELD), spoken = spoken == true)
    }

    private fun <T> readJson(raw: String, type: Class<T>): T? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            conversationMapper.readValue(raw.substring(start, end + 1), type)
        } catch (e: JacksonException) {
            logger.warn { "[Conversation] Unparseable model JSON: ${e.originalMessage}" }
            null
        }
    }
}
