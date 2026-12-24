package com.alirezaiyan.vokab.server.shared

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Locks every server sees, kept in `named_locks`, so a scheduled job runs on one of them only.
 *
 * Call from outside a transaction: the lock row has to be committed before others can see it.
 */
@Component
class NamedLocks(private val jdbc: JdbcTemplate, private val clock: Clock) {

    /**
     * True for the first caller in the current UTC-aligned [period], on any server; false for the
     * rest. Not released: it runs out when the period does.
     */
    fun claimPeriod(name: String, period: Duration): Boolean {
        val now = clock.millis()
        val until = (now / period.toMillis() + 1) * period.toMillis()
        val expiredTaken = jdbc.update(
            "UPDATE named_locks SET locked_until = ? WHERE name = ? AND locked_until <= ?",
            until, name, now,
        )
        return expiredTaken == 1 || jdbc.update(
            "INSERT INTO named_locks (name, locked_until) VALUES (?, ?) ON CONFLICT DO NOTHING",
            name, until,
        ) == 1
    }
}
