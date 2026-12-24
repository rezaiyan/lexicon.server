package com.alirezaiyan.vokab.server.ai

import com.alirezaiyan.vokab.server.shared.AuthUser
import com.alirezaiyan.vokab.server.shared.JpaEntity
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.DistributionSummary
import io.micrometer.core.instrument.MeterRegistry
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** What one model call consumed, as the provider reported it; any field may be missing. */
data class AiUsageReport(
    val promptTokens: Int?,
    val completionTokens: Int?,
    val costUsd: BigDecimal?,
    /** Part of [promptTokens] read from the provider's prompt cache at a fraction of the price. */
    val cachedTokens: Int? = null,
    /** `stop`, or `length` when the answer was cut off at max_tokens. */
    val finishReason: String? = null,
    val latencyMs: Long? = null,
)

/** Where [OpenRouterClient] reports each answered call. */
fun interface AiUsageRecorder {
    fun record(operation: AiOperation, model: String, usage: AiUsageReport)
}

/** One answered model call. Append-only; read in Metabase to price AI credits. */
@Entity
@Table(name = "ai_usage")
@Suppress("LongParameterList") // one constructor parameter per column
class AiUsage(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    val operation: AiOperation,

    @Column(nullable = false, length = 100)
    val model: String,

    @Column(name = "prompt_tokens")
    val promptTokens: Int? = null,

    @Column(name = "completion_tokens")
    val completionTokens: Int? = null,

    @Column(name = "cost_usd", precision = 12, scale = 8)
    val costUsd: BigDecimal? = null,

    @Column(name = "cached_tokens")
    val cachedTokens: Int? = null,

    @Column(name = "finish_reason", length = 32)
    val finishReason: String? = null,

    @Column(name = "latency_ms")
    val latencyMs: Long? = null,

    /** Who the call was for; null for background jobs, onboarding and deleted accounts. */
    @Column(name = "user_id")
    val userId: Long? = null,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant,
) : JpaEntity<Long>()

@Repository
interface AiUsageRepository : JpaRepository<AiUsage, Long> {
    @Query("SELECT COALESCE(SUM(u.costUsd), 0) FROM AiUsage u WHERE u.createdAt >= :since")
    fun costSince(since: Instant): BigDecimal
}

/**
 * Stores each call in `ai_usage` and adds its cost to the `ai.cost.usd{operation}` summary.
 * Bookkeeping only: a failure here is logged and never fails the AI call it describes.
 */
@Component
class JpaAiUsageRecorder(
    private val repository: AiUsageRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) : AiUsageRecorder {

    override fun record(operation: AiOperation, model: String, usage: AiUsageReport) {
        usage.costUsd?.let {
            DistributionSummary.builder("ai.cost.usd").tag("operation", operation.tag)
                .register(meterRegistry).record(it.toDouble())
        }
        runCatching {
            repository.save(
                AiUsage(
                    operation = operation,
                    model = model,
                    promptTokens = usage.promptTokens,
                    completionTokens = usage.completionTokens,
                    costUsd = usage.costUsd,
                    cachedTokens = usage.cachedTokens,
                    finishReason = usage.finishReason,
                    latencyMs = usage.latencyMs,
                    userId = (SecurityContextHolder.getContext().authentication?.principal as? AuthUser)?.id,
                    createdAt = Instant.now(clock),
                )
            )
        }.onFailure { logger.warn(it) { "Could not record AI usage for ${operation.tag}" } }
    }
}
