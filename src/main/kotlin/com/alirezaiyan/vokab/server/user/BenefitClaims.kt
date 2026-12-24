package com.alirezaiyan.vokab.server.user

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.JpaEntity
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private val logger = KotlinLogging.logger {}

/** What the person behind [identityHash] had received when they deleted their account. */
@Entity
@Table(name = "benefit_claims")
class BenefitClaim(
    @Id
    @Column(name = "identity_hash", length = 64)
    val identityHash: String,

    @Column(name = "period_start", nullable = false)
    val periodStart: Instant,

    @Column(name = "period_end", nullable = false)
    val periodEnd: Instant,

    /** Allowance used in that period. */
    @Column(name = "allowance_used", nullable = false)
    val allowanceUsed: Int,

    @Column(name = "conversation_used", nullable = false)
    val conversationUsed: Boolean,

    @Column(name = "invites_rewarded", nullable = false)
    val invitesRewarded: Int,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,
) : JpaEntity<String>() {
    override val id: String get() = identityHash
}

@Repository
interface BenefitClaimRepository : JpaRepository<BenefitClaim, String> {
    fun findByIdentityHashInAndExpiresAtAfter(hashes: Collection<String>, now: Instant): List<BenefitClaim>

    @Modifying
    @Query("DELETE FROM BenefitClaim c WHERE c.expiresAt <= :now")
    fun deleteExpired(now: Instant): Int
}

/**
 * One-time benefits are per person, not per account: deleting an account leaves a note of what was
 * received ([remember]), and whoever comes back with the same identity continues from it ([of]).
 *
 * People are recognized by their Apple id or verified email, never by `googleId`: that is the Firebase
 * id, which is new after a deletion. Only a keyed hash is stored, for [KEPT]. Without
 * `app.identity-hash-key` nothing is remembered; changing the key forgets every note.
 */
@Component
class BenefitClaims(
    private val claims: BenefitClaimRepository,
    private val userRepository: UserRepository,
    private val jdbc: NamedParameterJdbcTemplate,
    private val clock: Clock,
    appProperties: AppProperties,
) {
    private val key = appProperties.identityHashKey.toByteArray()

    init {
        if (key.isEmpty()) logger.warn { "app.identity-hash-key is not set: account deletions leave no benefit claims" }
    }

    /** What the user behind this account received in an earlier, deleted account; null for a new person. */
    @Transactional(readOnly = true)
    fun of(userId: Long): BenefitClaim? = userRepository.findById(userId).map(::of).orElse(null)

    private fun of(user: User): BenefitClaim? =
        claims.findByIdentityHashInAndExpiresAtAfter(hashesOf(user), Instant.now(clock)).maxByOrNull { it.periodEnd }

    /** Call before the user's rows are deleted, in the same transaction. */
    @Transactional
    fun remember(user: User) {
        val hashes = hashesOf(user)
        val earlier = of(user)
        val params = mapOf("userId" to user.requireId())
        // Hibernate stores instants in UTC, whatever the server's time zone
        val period = jdbc.query(CREDIT_PERIOD, params) { row, _ ->
            CreditPeriod(
                row.getObject("period_start", LocalDateTime::class.java).toInstant(ZoneOffset.UTC),
                row.getObject("period_end", LocalDateTime::class.java).toInstant(ZoneOffset.UTC),
                row.getInt("used"),
            )
        }.firstOrNull() ?: earlier?.let { CreditPeriod(it.periodStart, it.periodEnd, it.allowanceUsed) }
        if (hashes.isEmpty() || period == null) return // nothing received, nothing to remember

        val conversationUsed = jdbc.queryForObject(CONVERSATION_USED, params, Boolean::class.java) == true
        val invitesRewarded = jdbc.queryForObject(INVITES_REWARDED, params, Int::class.java) ?: 0
        claims.saveAll(
            hashes.map { hash ->
                BenefitClaim(
                    identityHash = hash,
                    periodStart = period.start,
                    periodEnd = period.end,
                    allowanceUsed = period.used,
                    conversationUsed = conversationUsed || earlier?.conversationUsed == true,
                    invitesRewarded = maxOf(invitesRewarded, earlier?.invitesRewarded ?: 0),
                    expiresAt = Instant.now(clock).plus(KEPT),
                )
            },
        )
    }

    @Scheduled(fixedDelayString = "P1D", initialDelayString = "PT10M")
    @Transactional
    fun forgetExpired() {
        val forgotten = claims.deleteExpired(Instant.now(clock))
        if (forgotten > 0) logger.info { "Forgot $forgotten expired benefit claims" }
    }

    /** Empty without a key, and for accounts nobody signs in to with Google or Apple (CI, showcase). */
    private fun hashesOf(user: User): List<String> {
        if (key.isEmpty() || user.googleId == null && user.appleId == null) return emptyList()
        return listOfNotNull(
            user.appleId?.let { "apple:$it" },
            "email:${user.email}".takeUnless { isApplePlaceholderEmail(user.email) },
        ).map { identity ->
            val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }
            HexFormat.of().formatHex(mac.doFinal(identity.toByteArray()))
        }
    }

    private class CreditPeriod(val start: Instant, val end: Instant, val used: Int)

    private companion object {
        const val HMAC = "HmacSHA256"
        val KEPT: Duration = Duration.ofDays(365)

        // Read with SQL, like UserDataPurger deletes: `user` must not depend on the features above it.
        // The lock keeps a spend from slipping in between this and the deletion.
        const val CREDIT_PERIOD = """
            SELECT w.period_start, w.period_end, w.carried_use + GREATEST(0, -(
                SELECT COALESCE(SUM(t.allowance_delta), 0) FROM credit_transactions t
                WHERE t.user_id = w.user_id AND t.type IN ('SPEND', 'REFUND') AND t.created_at >= w.period_start
            )) AS used
            FROM credit_wallets w WHERE w.user_id = :userId FOR UPDATE
        """
        const val CONVERSATION_USED = "SELECT EXISTS (SELECT 1 FROM conversation_sessions WHERE user_id = :userId)"
        const val INVITES_REWARDED = "SELECT COALESCE(MAX(rewarded), 0) FROM invite_codes WHERE user_id = :userId"
    }
}
