package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.ai.AiClient
import com.alirezaiyan.vokab.server.ai.AiOperation
import com.alirezaiyan.vokab.server.ai.ChatMessage
import com.alirezaiyan.vokab.server.ai.asPromptLabel
import com.alirezaiyan.vokab.server.credits.CreditAction
import com.alirezaiyan.vokab.server.credits.CreditCharger
import com.alirezaiyan.vokab.server.credits.CreditSpend
import com.alirezaiyan.vokab.server.shared.ConversationBlockUsedUpException
import com.alirezaiyan.vokab.server.shared.ConversationExpiredException
import com.alirezaiyan.vokab.server.shared.UpstreamServiceException
import com.alirezaiyan.vokab.server.user.BenefitClaims
import com.alirezaiyan.vokab.server.words.WordQueryService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale

private val logger = KotlinLogging.logger {}

/**
 * The voice partner. The app transcribes speech on the device and sends text; this keeps the
 * transcript, asks the model for each reply and writes the recap. Model calls run outside any
 * transaction (they take seconds); only the short writes around them are transactional.
 *
 * Paid in credit blocks of [TURNS_PER_BLOCK] turns: starting buys the first, and a turn past the
 * paid ones needs the learner's yes (`extendBlock`). A block whose reply fails is refunded.
 *
 * Everything that calls the model or spends credits runs inside a lease (see [ConversationLeases]),
 * so requests sent at the same time are handled one after another.
 */
@Service
@Suppress(
    "LongParameterList", // Spring-injected collaborators
    "TooManyFunctions", // one small step each of start, turn and end
)
class ConversationService(
    private val sessionRepository: ConversationSessionRepository,
    private val turnRepository: ConversationTurnRepository,
    private val memoryService: LearnerMemoryService,
    private val aiClient: AiClient,
    private val wordQueryService: WordQueryService,
    private val creditCharger: CreditCharger,
    private val leases: ConversationLeases,
    private val benefitClaims: BenefitClaims,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val writeTx = TransactionTemplate(transactionManager)

    fun start(userId: Long, request: StartConversationRequest): StartConversationResponse =
        leases.forStart(userId) {
            val existing = sessionRepository.findByUserIdAndClientSessionId(userId, request.clientSessionId)
            when {
                existing == null -> open(userId, request)
                existing.isActiveAt(Instant.now(clock)) -> existing.toStartResponse()
                else -> throw ConversationExpiredException()
            }
        }

    private fun open(userId: Long, request: StartConversationRequest): StartConversationResponse {
        val language = ConversationInput.languageCode(request.language)
        val nativeLanguage = ConversationInput.languageCode(request.nativeLanguage)
        val level = ConversationInput.level(request.level)
        val focusWords = if (request.options.dueWords) focusWords(userId, language) else emptyList()
        val brief = PartnerBrief(
            language = ConversationInput.displayName(language),
            nativeLanguage = ConversationInput.displayName(nativeLanguage),
            level = level,
            scenario = request.scenario,
            corrections = request.options.corrections,
            focusWords = focusWords,
            memory = memoryService.load(userId, language),
            sessionCorrections = emptyList(),
            turnsSinceCorrection = null,
        )
        val create = { spend: CreditSpend? ->
            val opening = reply(
                ConversationPrompts.system(brief),
                listOf(ChatMessage(ChatMessage.Role.USER, ConversationPrompts.OPENING_CUE)),
            )
            val now = Instant.now(clock)
            write {
                sessionRepository.save(
                    ConversationSession(
                        userId = userId,
                        clientSessionId = request.clientSessionId,
                        language = language,
                        nativeLanguage = nativeLanguage,
                        level = level,
                        scenario = request.scenario,
                        optCorrections = request.options.corrections,
                        optDueWords = request.options.dueWords,
                        optRecap = request.options.recap,
                        focusWords = conversationMapper.writeValueAsString(focusWords),
                        opening = opening.reply,
                        turnsPaid = TURNS_PER_BLOCK,
                        startedAt = now,
                        lastTurnAt = now,
                        startSpendId = spend?.transactionId,
                    ),
                )
            }
        }
        // The first conversation ever is free, so free users can try the partner before paying for it.
        val session = if (isFirstConversation(userId)) {
            create(null)
        } else {
            creditCharger.charge(userId, CreditAction.CONVERSATION_BLOCK, work = create)
        }
        logger.info {
            "Conversation ${session.id} started: userId=$userId, language=$language, scenario=${request.scenario}"
        }
        return session.toStartResponse()
    }

    /** True until the learner's first conversation, in any account of theirs, has started: that one costs no credits. */
    fun isFirstConversation(userId: Long): Boolean =
        !sessionRepository.existsByUserId(userId) && benefitClaims.of(userId)?.conversationUsed != true

    /** The conversation the learner last left open, to pick up where it stopped (the app was closed or killed). */
    fun current(userId: Long): CurrentConversationResponse {
        val session = sessionRepository
            .findFirstByUserIdAndStatusOrderByLastTurnAtDesc(userId, ConversationStatus.ACTIVE)
            ?.takeIf { it.isActiveAt(Instant.now(clock)) }
            ?: return CurrentConversationResponse(null)
        val turns = turnRepository.findAllBySessionIdOrderBySeq(requireNotNull(session.id))
        return CurrentConversationResponse(session.toOpenConversation(turns))
    }

    fun turn(userId: Long, sessionId: Long, request: ConversationTurnRequest): PartnerReplyDto {
        owned(userId, sessionId)
        return leases.forSession(sessionId) { answer(userId, sessionId, request) }
    }

    private fun answer(userId: Long, sessionId: Long, request: ConversationTurnRequest): PartnerReplyDto {
        val session = owned(userId, sessionId)
        turnRepository.findBySessionIdAndClientTurnId(sessionId, request.clientTurnId)
            ?.let { return it.toReply().copy(turnsLeft = session.turnsLeft()) }
        if (!session.isActiveAt(Instant.now(clock))) throw ConversationExpiredException()

        if (session.turnsLeft() > 0) return exchange(session, request, newTurns = 0)
        if (!request.extendBlock) throw ConversationBlockUsedUpException()
        return creditCharger.charge(userId, CreditAction.CONVERSATION_BLOCK) {
            exchange(session, request, newTurns = TURNS_PER_BLOCK)
        }
    }

    /** One learner line and the partner's answer, stored with [newTurns] more paid turns. */
    private fun exchange(
        session: ConversationSession,
        request: ConversationTurnRequest,
        newTurns: Int,
    ): PartnerReplyDto {
        val sessionId = requireNotNull(session.id)
        val text = request.text.trim()
        val history = turnRepository.findAllBySessionIdOrderBySeq(sessionId)
        val brief = session.brief(history)
        val note = ConversationPrompts.turnNote(brief).orEmpty()
        val messages = historyMessages(session, history) + ChatMessage(ChatMessage.Role.USER, text + note)
        val system = ConversationPrompts.system(brief)
        val previous = history.lastOrNull()?.reply ?: session.opening
        // The model sometimes says its last line again instead of answering; one retry fixes it.
        val answer = reply(system, messages).takeUnless { it.reply.sameLineAs(previous) }
            ?: reply(system, messages.dropLast(1) + messages.last().copy(text = "$text$note\n$REPEATED_LINE"))
        // The model sometimes repeats an earlier correction: one has to quote this message to be shown.
        val reply = answer.correction
            ?.takeUnless { text.normalized().contains(it.original.normalized()) }
            ?.let { answer.copy(correction = null) }
            ?: answer

        return write {
            val fresh = checkNotNull(sessionRepository.findForUpdate(sessionId)) { "Conversation $sessionId is gone" }
            fresh.turnsPaid += newTurns
            // The lease already keeps others out; this holds even if it ran out while the model answered
            if (fresh.status != ConversationStatus.ACTIVE) throw ConversationExpiredException()
            if (fresh.turnsLeft() == 0) throw ConversationBlockUsedUpException()
            fresh.turnsUsed += 1
            fresh.lastTurnAt = Instant.now(clock)
            turnRepository.save(
                ConversationTurn(
                    sessionId = sessionId,
                    seq = fresh.turnsUsed,
                    clientTurnId = request.clientTurnId,
                    userText = text,
                    reply = reply.reply,
                    correction = reply.correction?.let(conversationMapper::writeValueAsString),
                    createdAt = fresh.lastTurnAt,
                ),
            )
            reply.copy(turnsLeft = fresh.turnsLeft())
        }
    }

    /**
     * Ends the session; idempotent. When nothing was said, the learner got nothing for the first block, so
     * its credits go back. When the recap they asked for can't be written, this fails and the session stays
     * open, so asking again can still get it; [giveUp] ends it without one.
     */
    fun end(userId: Long, sessionId: Long, giveUp: Boolean = false): EndConversationResponse {
        val session = owned(userId, sessionId)
        if (session.status == ConversationStatus.ENDED) return EndConversationResponse(session.storedRecap())
        return leases.forSession(sessionId) { close(userId, sessionId, giveUp) }
    }

    private fun close(userId: Long, sessionId: Long, giveUp: Boolean): EndConversationResponse {
        val session = owned(userId, sessionId)
        if (session.status == ConversationStatus.ENDED) return EndConversationResponse(session.storedRecap())

        val turns = turnRepository.findAllBySessionIdOrderBySeq(sessionId)
        val memory = memoryService.load(userId, session.language)
        // Reviewed even with the recap off: it is also how the partner remembers the learner.
        val review = if (turns.isNotEmpty()) reviewFor(session, turns, memory) else null
        val recapFailed = review == null && turns.isNotEmpty() && session.optRecap
        if (recapFailed && !giveUp) {
            throw UpstreamServiceException("Conversation recap could not be written")
        }
        val recap = review?.recap?.takeIf { session.optRecap }
        write {
            val fresh = sessionRepository.findById(sessionId).orElseThrow()
            fresh.status = ConversationStatus.ENDED
            fresh.endedAt = Instant.now(clock)
            fresh.recap = recap?.let(conversationMapper::writeValueAsString)
            if (fresh.turnsUsed == 0) fresh.startSpendId?.let { creditCharger.refund(userId, it) }
            review?.let {
                // Without an estimate, the level they chose is the best guess.
                val lessons = it.lessons.copy(level = it.lessons.level ?: session.level)
                memoryService.remember(userId, session.language, lessons)
            }
        }
        logger.info { "Conversation $sessionId ended after ${turns.size} turns" }
        return EndConversationResponse(recap)
    }

    // ── Model calls ──────────────────────────────────────────────────────────────────────────

    private fun reply(system: String, messages: List<ChatMessage>): PartnerReplyDto {
        val raw = aiClient.chat(system, messages, AiOperation.CONVERSATION_TURN)
            ?: throw UpstreamServiceException("Conversation model returned no text")
        return ConversationReplyParser.parseReply(raw)
            ?: throw UpstreamServiceException("Conversation model returned nothing speakable")
    }

    private fun reviewFor(
        session: ConversationSession,
        turns: List<ConversationTurn>,
        memory: LearnerMemory,
    ): SessionReview? = runCatching {
        val system = ConversationPrompts.recapSystem(
            ConversationInput.displayName(session.language),
            ConversationInput.displayName(session.nativeLanguage),
            session.level,
            memory.patterns.map { it.pattern },
            memory.facts,
        )
        val transcript = ConversationPrompts.transcript(session.opening, turns)
        aiClient.chat(system, listOf(ChatMessage(ChatMessage.Role.USER, transcript)), AiOperation.CONVERSATION_RECAP)
            ?.let(ConversationReplyParser::parseReview)
    }.onFailure { logger.warn(it) { "Review of conversation ${session.id} failed" } }.getOrNull()

    // ── Helpers ──────────────────────────────────────────────────────────────────────────────

    private fun owned(userId: Long, sessionId: Long): ConversationSession =
        sessionRepository.findByIdAndUserId(sessionId, userId) ?: throw NoSuchElementException("Conversation not found")

    /** The learner's due words in [language], cleaned for the prompt. */
    private fun focusWords(userId: Long, language: String): List<String> =
        // shortcut: filters a page of due words in memory; add a language filter to the query if lists get long
        wordQueryService.listDue(userId, DUE_WORDS_SCANNED)
            .filter { it.targetLanguage.substringBefore('-').equals(language, ignoreCase = true) }
            .map { it.originalWord.asPromptLabel() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_FOCUS_WORDS)

    private fun ConversationSession.brief(history: List<ConversationTurn>): PartnerBrief {
        val corrections = history.map { turn ->
            turn.correction?.let { conversationMapper.readValue<CorrectionDto>(it) }
        }
        val lastCorrected = corrections.indexOfLast { it?.spoken == true }
        return PartnerBrief(
            language = ConversationInput.displayName(language),
            nativeLanguage = ConversationInput.displayName(nativeLanguage),
            level = level,
            scenario = scenario,
            corrections = optCorrections,
            focusWords = focusWordList(),
            memory = memoryService.load(userId, language),
            sessionCorrections = corrections.filterNotNull(),
            turnsSinceCorrection = if (lastCorrected < 0) null else history.size - 1 - lastCorrected,
            learnerTurn = history.size + 1,
        )
    }

    @Suppress("UNCHECKED_CAST") // execute() is typed T? only because the callback may return null
    private fun <T> write(block: () -> T): T = writeTx.execute { block() } as T

    companion object {
        /** How long a paused or abandoned conversation can still be continued; its turns are paid for. */
        val RESUME_WINDOW: Duration = Duration.ofDays(7)

        /** Most exchanges sent with a turn; just after dropping old ones, [HISTORY_STEP] - 1 fewer. */
        const val HISTORY_EXCHANGES = 16
        const val HISTORY_STEP = 8

        private const val REPEATED_LINE =
            "(Note from the app: your previous answer only repeated what you said before. Answer their message.)"

        /** Turns one [CreditAction.CONVERSATION_BLOCK] buys; cost per block is in `app.credits.costs`. */
        const val TURNS_PER_BLOCK = 20
        private const val DUE_WORDS_SCANNED = 60
        private const val MAX_FOCUS_WORDS = 8
    }
}

/**
 * Opening cue and reply, then the latest exchanges; always starts with a user message. Old ones are
 * dropped [ConversationService.HISTORY_STEP] at a time: dropping one per turn would change the start
 * of the prompt every time, and nothing could be read from the cache.
 */
private fun historyMessages(session: ConversationSession, turns: List<ConversationTurn>): List<ChatMessage> {
    val opening = listOf(
        ChatMessage(ChatMessage.Role.USER, ConversationPrompts.OPENING_CUE),
        ChatMessage(ChatMessage.Role.ASSISTANT, session.opening),
    )
    val step = ConversationService.HISTORY_STEP
    val surplus = (turns.size - ConversationService.HISTORY_EXCHANGES).coerceAtLeast(0)
    val dropped = (surplus + step - 1) / step * step
    val recent = turns.drop(dropped).flatMap {
        listOf(ChatMessage(ChatMessage.Role.USER, it.userText), ChatMessage(ChatMessage.Role.ASSISTANT, it.reply))
    }
    return if (dropped == 0) opening + recent else recent
}

internal fun String.normalized() = lowercase().filter { it.isLetterOrDigit() }

private fun String.sameLineAs(other: String): Boolean = normalized() == other.normalized()

private fun ConversationSession.focusWordList(): List<String> = conversationMapper.readValue(focusWords)

private fun ConversationSession.isActiveAt(now: Instant): Boolean =
    status == ConversationStatus.ACTIVE && !lastTurnAt.isBefore(now.minus(ConversationService.RESUME_WINDOW))

private fun ConversationSession.turnsLeft(): Int = (turnsPaid - turnsUsed).coerceAtLeast(0)

private fun ConversationSession.toStartResponse() = StartConversationResponse(
    sessionId = requireNotNull(id),
    opening = PartnerReplyDto(reply = opening),
    focusWords = focusWordList(),
    turnsLeft = turnsLeft(),
)

private fun ConversationSession.toOpenConversation(turns: List<ConversationTurn>) = OpenConversationDto(
    sessionId = requireNotNull(id),
    language = language,
    nativeLanguage = nativeLanguage,
    level = level,
    scenario = scenario,
    options = ConversationOptionsDto(corrections = optCorrections, dueWords = optDueWords, recap = optRecap),
    opening = opening,
    focusWords = focusWordList(),
    turnsLeft = turnsLeft(),
    turns = turns.map { turn ->
        val reply = turn.toReply()
        PastTurnDto(text = turn.userText, reply = reply.reply, correction = reply.correction)
    },
)

private fun ConversationTurn.toReply() = PartnerReplyDto(
    reply = reply,
    correction = correction?.let { conversationMapper.readValue<CorrectionDto>(it) },
)

private fun ConversationSession.storedRecap(): RecapDto? = recap?.let { conversationMapper.readValue<RecapDto>(it) }

/** Validates the client's language and level labels before they reach a prompt. */
internal object ConversationInput {
    private val LEVELS = setOf("A1", "A2", "B1", "B2", "C1", "C2")
    private const val DEFAULT_LEVEL = "B1"
    private const val MAX_ECHO = 16

    /** A language code the JDK knows (`de`, `pt-BR`), lowercased base; throws for anything else. */
    fun languageCode(raw: String): String {
        val code = raw.trim().substringBefore('-').substringBefore('_').lowercase()
        require(code.length in 2..3 && code.all { it in 'a'..'z' } && displayName(code) != code) {
            "Unsupported language: ${raw.take(MAX_ECHO)}"
        }
        return code
    }

    fun level(raw: String?): String {
        val value = raw?.trim()?.uppercase()?.ifEmpty { null } ?: return DEFAULT_LEVEL
        require(value in LEVELS) { "Level must be one of $LEVELS" }
        return value
    }

    fun displayName(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
}
