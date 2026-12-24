package com.alirezaiyan.vokab.server.credits

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
interface CreditWalletRepository : JpaRepository<CreditWallet, Long> {

    /** Row lock for the rest of the transaction: concurrent spends of one user run one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM CreditWallet w WHERE w.userId = :userId")
    fun findForUpdate(userId: Long): CreditWallet?

    /**
     * Creates the wallet unless it exists. Insert-or-skip instead of check-then-insert, so two
     * first requests of a new user racing each other can't fail on the primary key.
     * Returns 1 when this call created it. No conflict target, so the SQL also runs on H2 (dev
     * profile); the primary key is the table's only unique constraint, so the meaning is the same.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO credit_wallets
                (user_id, tier, allowance_remaining, period_start, period_end, bonus_balance, created_at, updated_at)
            VALUES (:userId, :tier, :allowance, :periodStart, :periodEnd, :bonus, :now, :now)
            ON CONFLICT DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        userId: Long,
        tier: String,
        allowance: Int,
        periodStart: Instant,
        periodEnd: Instant,
        bonus: Int,
        now: Instant,
    ): Int
}

@Repository
interface CreditTransactionRepository : JpaRepository<CreditTransaction, Long> {
    fun existsByReferenceId(referenceId: Long): Boolean

    fun findByUserIdAndTypeAndCreatedAtGreaterThanEqual(
        userId: Long,
        type: CreditTransactionType,
        since: Instant,
    ): List<CreditTransaction>

    /** Net allowance movement of the given ledger types since [since] (negative = consumed). */
    @Query(
        "SELECT COALESCE(SUM(t.allowanceDelta), 0) FROM CreditTransaction t " +
            "WHERE t.userId = :userId AND t.type IN :types AND t.createdAt >= :since"
    )
    fun sumAllowanceDeltaSince(userId: Long, types: Collection<CreditTransactionType>, since: Instant): Long
}

/** Allowance a user spent since [since], refunds taken off. */
fun CreditTransactionRepository.allowanceUsedSince(userId: Long, since: Instant): Int =
    -sumAllowanceDeltaSince(userId, USAGE_TYPES, since).coerceAtMost(0L).toInt()

/** Ledger rows that reflect actual use of the allowance (spends and their refunds). */
private val USAGE_TYPES = listOf(CreditTransactionType.SPEND, CreditTransactionType.REFUND)
