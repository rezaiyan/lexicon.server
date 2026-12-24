package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.IdempotencyKeyReusedException
import com.alirezaiyan.vokab.server.shared.JpaEntity
import com.alirezaiyan.vokab.server.shared.RequestInProgressException
import com.alirezaiyan.vokab.server.shared.longestAiWork
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat

private val logger = KotlinLogging.logger {}

/** One paid request by its Idempotency-Key, and the answer it got. Never holds the request itself. */
@Entity
@Table(
    name = "paid_requests",
    uniqueConstraints = [UniqueConstraint(columnNames = ["user_id", "request_key"])],
)
class PaidRequest(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Column(name = "request_key", nullable = false, length = 64)
    val requestKey: String,

    /** SHA-256 of the request, so a key can't be reused for a different one. */
    @Column(nullable = false, length = 64)
    val fingerprint: String,

    /** The answer as JSON; null while the work is running. */
    @Column(columnDefinition = "TEXT")
    val response: String? = null,

    @Column(name = "busy_until", nullable = false)
    val busyUntil: Instant,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) : JpaEntity<Long>()

@Repository
interface PaidRequestRepository : JpaRepository<PaidRequest, Long> {
    fun findByUserIdAndRequestKey(userId: Long, requestKey: String): PaidRequest?

    /** 1 when this call created the row. No conflict target, so it also runs on H2. */
    @Modifying
    @Transactional
    @Query(
        value = """
            INSERT INTO paid_requests (user_id, request_key, fingerprint, busy_until, created_at)
            VALUES (:userId, :requestKey, :fingerprint, :until, :now)
            ON CONFLICT DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(userId: Long, requestKey: String, fingerprint: String, until: Instant, now: Instant): Int

    /** 1 when the work died with its server and is now the caller's to repeat. */
    @Modifying
    @Transactional
    @Query(
        "UPDATE PaidRequest r SET r.busyUntil = :until " +
            "WHERE r.id = :id AND r.response IS NULL AND r.busyUntil < :now"
    )
    fun takeOver(id: Long, now: Instant, until: Instant): Int

    @Modifying
    @Transactional
    @Query(
        "UPDATE PaidRequest r SET r.response = :response " +
            "WHERE r.userId = :userId AND r.requestKey = :requestKey AND r.busyUntil = :until"
    )
    fun finish(userId: Long, requestKey: String, until: Instant, response: String): Int

    @Modifying
    @Transactional
    @Query(
        "DELETE FROM PaidRequest r WHERE r.userId = :userId AND r.requestKey = :requestKey " +
            "AND r.busyUntil = :until AND r.response IS NULL"
    )
    fun forget(userId: Long, requestKey: String, until: Instant): Int

    @Modifying
    @Transactional
    @Query("DELETE FROM PaidRequest r WHERE r.createdAt < :before")
    fun deleteCreatedBefore(before: Instant): Int
}

/**
 * Runs the work behind a paid request once per Idempotency-Key, so a retry after a lost connection
 * gets the answer that was already paid for:
 * - same key, answered: the stored answer, no work and no charge;
 * - same key, still running: [RequestInProgressException] (409), ask again shortly;
 * - same key, failed: the row is gone, so it runs again;
 * - same key, different request: [IdempotencyKeyReusedException] (422);
 * - no key (older apps): just runs.
 *
 * Charge inside the work, so a replay never charges.
 */
@Component
class PaidRequests(
    private val repository: PaidRequestRepository,
    private val objectMapper: ObjectMapper,
    private val appProperties: AppProperties,
    private val clock: Clock,
) {
    /** [call] and [request] say who asks for what; [type] is what [work] answers with. */
    fun <T : Any> once(call: PaidCall, request: Any, type: Class<T>, work: () -> T): T {
        val key = call.idempotencyKey ?: return work()
        require(key.length in 1..MAX_KEY_LENGTH) { "Idempotency-Key must have 1 to $MAX_KEY_LENGTH characters" }

        val fingerprint = fingerprint(call.operation, request)
        // Whole microseconds, as the database stores them, so finish and forget find the same value
        val now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS)
        val until = now.plus(appProperties.openrouter.longestAiWork())
        stored(call.userId, key, fingerprint, now, until)?.let { return objectMapper.readValue(it, type) }

        val result = runCatching(work)
            .onFailure { bestEffort { repository.forget(call.userId, key, until) } }
            .getOrThrow()
        bestEffort { repository.finish(call.userId, key, until, objectMapper.writeValueAsString(result)) }
        return result
    }

    /** The stored answer, or null when the caller now owns the key and has to do the work. */
    private fun stored(userId: Long, key: String, fingerprint: String, now: Instant, until: Instant): String? {
        if (repository.insertIfAbsent(userId, key, fingerprint, until, now) == 1) return null
        val existing = repository.findByUserIdAndRequestKey(userId, key)
        if (existing != null && existing.fingerprint != fingerprint) throw IdempotencyKeyReusedException()
        existing?.response?.let { return it }
        // No row: the first request failed this very moment, so the next try starts fresh
        val takenOver = existing?.id?.let { repository.takeOver(it, now, until) } == 1
        if (!takenOver) throw RequestInProgressException()
        return null
    }

    private fun fingerprint(operation: String, request: Any): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(operation.toByteArray())
        digest.update(objectMapper.writeValueAsBytes(request))
        return HexFormat.of().formatHex(digest.digest())
    }

    /** Bookkeeping trouble must not cost the learner an answer that is already there. */
    private fun bestEffort(block: () -> Unit) {
        runCatching(block).onFailure { logger.error(it) { "Bookkeeping of a paid request failed" } }
    }

    @Scheduled(cron = "0 25 * * * *") // hourly
    fun deleteOld() {
        val deleted = repository.deleteCreatedBefore(Instant.now(clock).minus(KEPT))
        if (deleted > 0) logger.info { "Deleted $deleted paid requests older than $KEPT" }
    }

    companion object {
        const val HEADER = "Idempotency-Key"
        private const val MAX_KEY_LENGTH = 64
        private val KEPT: Duration = Duration.ofHours(24)
    }
}

/** Who sent which paid request; [idempotencyKey] is null for apps that don't send one. */
data class PaidCall(val userId: Long, val idempotencyKey: String?, val operation: String)

inline fun <reified T : Any> PaidRequests.once(call: PaidCall, request: Any, noinline work: () -> T): T =
    once(call, request, T::class.java, work)
