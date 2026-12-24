package com.alirezaiyan.vokab.server.notification

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.ZoneOffset

/** How the pushes of one type did; studied24h = the learner reviewed a word within 24 hours after it. */
data class PushTypeWeek(val type: String, val sent: Int, val learners: Int, val opened: Int, val studied24h: Int)

@Component
class PushWeekQueries(private val jdbc: NamedParameterJdbcTemplate) {

    /** Pushes sent in [from, to), most sent first. End at least 24 hours ago, or late studying is missed. */
    @Transactional(readOnly = true)
    fun byType(from: Instant, to: Instant): List<PushTypeWeek> =
        jdbc.query(
            BY_TYPE_SQL,
            mapOf("from" to from.atOffset(ZoneOffset.UTC), "to" to to.atOffset(ZoneOffset.UTC)),
        ) { rs, _ ->
            PushTypeWeek(
                type = rs.getString("type"),
                sent = rs.getInt("sent"),
                learners = rs.getInt("learners"),
                opened = rs.getInt("opened"),
                studied24h = rs.getInt("studied24h"),
            )
        }

    private companion object {
        val BY_TYPE_SQL = """
            SELECT l.notification_type AS type,
                   COUNT(*) AS sent,
                   COUNT(DISTINCT l.user_id) AS learners,
                   COUNT(l.opened_at) AS opened,
                   COUNT(*) FILTER (WHERE EXISTS (
                       SELECT 1 FROM review_events e
                       WHERE e.user_id = l.user_id
                         AND e.reviewed_at >= EXTRACT(EPOCH FROM l.sent_at) * 1000
                         AND e.reviewed_at < EXTRACT(EPOCH FROM l.sent_at) * 1000 + 86400000
                   )) AS studied24h
            FROM notification_log l
            WHERE l.sent_at >= :from AND l.sent_at < :to
            GROUP BY l.notification_type
            ORDER BY sent DESC, type
        """.trimIndent()
    }
}
