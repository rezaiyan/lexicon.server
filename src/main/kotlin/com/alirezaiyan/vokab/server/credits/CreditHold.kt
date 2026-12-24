package com.alirezaiyan.vokab.server.credits

import com.alirezaiyan.vokab.server.shared.JpaEntity
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** A spend whose work is still running; gone once the answer is there or the credits went back. */
@Entity
@Table(name = "credit_holds")
class CreditHold(
    @Id
    @Column(name = "spend_id")
    val spendId: Long,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,
) : JpaEntity<Long>() {
    override val id: Long get() = spendId
}

@Repository
interface CreditHoldRepository : JpaRepository<CreditHold, Long> {
    @Modifying
    @Query("DELETE FROM CreditHold h WHERE h.spendId = :spendId")
    fun release(spendId: Long): Int

    fun findByExpiresAtBeforeOrderByExpiresAt(moment: Instant, limit: Limit): List<CreditHold>
}

/**
 * Gives credits back for work that never finished: the server died between charge and answer, or a
 * refund failed. Safe on several servers at once, because a spend is refunded at most once.
 */
@Component
class CreditHoldRepair(
    private val holdRepository: CreditHoldRepository,
    private val creditService: CreditService,
    private val clock: Clock,
) {
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
    fun refundExpired() {
        holdRepository.findByExpiresAtBeforeOrderByExpiresAt(Instant.now(clock), Limit.of(BATCH)).forEach { hold ->
            runCatching { creditService.refund(hold.userId, hold.spendId) }
                .onSuccess { logger.warn { "Refunded unfinished spend ${hold.spendId} of userId=${hold.userId}" } }
                .onFailure { logger.error(it) { "Refund of unfinished spend ${hold.spendId} failed" } }
        }
    }

    private companion object {
        const val BATCH = 200
    }
}
