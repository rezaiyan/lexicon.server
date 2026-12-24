package com.alirezaiyan.vokab.server.conversation

import com.alirezaiyan.vokab.server.shared.JpaEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

enum class ConversationStatus { ACTIVE, ENDED }

/** One spoken practice session with the voice partner. The server keeps the transcript; the app sends only new lines. */
@Entity
@Table(name = "conversation_sessions")
@Suppress("LongParameterList") // one constructor parameter per column
class ConversationSession(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: Long,

    @Column(name = "client_session_id", nullable = false, length = 64, updatable = false)
    val clientSessionId: String,

    /** Language code being practised, e.g. `de`. */
    @Column(nullable = false, length = 16, updatable = false)
    val language: String,

    @Column(name = "native_language", nullable = false, length = 16, updatable = false)
    val nativeLanguage: String,

    /** CEFR level, `A1`..`C2`. */
    @Column(nullable = false, length = 8, updatable = false)
    val level: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32, updatable = false)
    val scenario: Scenario,

    @Column(name = "opt_corrections", nullable = false, updatable = false)
    val optCorrections: Boolean,

    @Column(name = "opt_due_words", nullable = false, updatable = false)
    val optDueWords: Boolean,

    @Column(name = "opt_recap", nullable = false, updatable = false)
    val optRecap: Boolean,

    /** JSON array of words the partner may weave in. */
    @Column(name = "focus_words", nullable = false, updatable = false)
    val focusWords: String,

    /** The partner's first line, so the transcript and retries of the start call can replay it. */
    @Column(nullable = false, updatable = false)
    val opening: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    var status: ConversationStatus = ConversationStatus.ACTIVE,

    @Column(name = "turns_used", nullable = false)
    var turnsUsed: Int = 0,

    /** Turns bought so far, one credit block at a time; a turn past this needs a new block. */
    @Column(name = "turns_paid", nullable = false)
    var turnsPaid: Int = 0,

    /** JSON recap, written when the session ends with the recap option on. */
    @Column
    var recap: String? = null,

    @Column(name = "started_at", nullable = false, updatable = false)
    val startedAt: Instant,

    @Column(name = "last_turn_at", nullable = false)
    var lastTurnAt: Instant,

    @Column(name = "ended_at")
    var endedAt: Instant? = null,

    /** End of the lease of the request working on this session (see [ConversationLeases]). */
    @Column(name = "busy_until")
    var busyUntil: Instant? = null,

    /** The spend that bought the first block; null when it was free. Refunded if no turn is ever taken. */
    @Column(name = "start_spend_id", updatable = false)
    val startSpendId: Long? = null,
) : JpaEntity<Long>()

/** One row per learner who ever started a conversation: the lease of the start in progress, if any. */
@Entity
@Table(name = "conversation_start_leases")
class ConversationStartLease(
    @Id
    @Column(name = "user_id")
    val userId: Long,

    @Column(name = "busy_until")
    var busyUntil: Instant? = null,
) : JpaEntity<Long>() {
    override val id: Long get() = userId

    /** The id is assigned by us, never by the database. */
    override fun isTransient(): Boolean = false
}

/** One exchange: what the learner said (as transcribed on the device) and the partner's answer. */
@Entity
@Table(name = "conversation_turns")
@Suppress("LongParameterList") // one constructor parameter per column
class ConversationTurn(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "session_id", nullable = false, updatable = false)
    val sessionId: Long,

    @Column(nullable = false, updatable = false)
    val seq: Int,

    @Column(name = "client_turn_id", nullable = false, length = 64, updatable = false)
    val clientTurnId: String,

    @Column(name = "user_text", nullable = false, updatable = false)
    val userText: String,

    @Column(nullable = false, updatable = false)
    val reply: String,

    /** JSON correction of [userText], or null. */
    @Column(updatable = false)
    val correction: String?,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : JpaEntity<Long>()

/** What the partner remembers about a learner in one language, carried from session to session. */
@Entity
@Table(name = "conversation_learner_memory")
class LearnerMemoryEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: Long,

    @Column(nullable = false, length = 16, updatable = false)
    val language: String,

    /** JSON array of strings. */
    @Column(nullable = false)
    var facts: String,

    /** JSON array of [MistakePattern]. */
    @Column(nullable = false)
    var patterns: String,

    /** CEFR level the learner showed last time. */
    @Column(length = 8)
    var level: String? = null,

    @Column(name = "next_focus")
    var nextFocus: String? = null,

    @Column(nullable = false)
    var sessions: Int = 0,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) : JpaEntity<Long>()
