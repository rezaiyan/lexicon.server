package com.alirezaiyan.vokab.server.shared

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Locks every server sees, kept in `named_locks`: for work that must not run twice at once but takes
 * too long to hold a database transaction open (model calls, scheduled jobs). Each lock expires on
 * its own, so a crashed server can't block others for good.
 *
 * Call from outside a transaction: the lock row has to be committed before others can see it.
 */
@Component
class NamedLocks(private val jdbc: JdbcTemplate, private val clock: Clock) {

    /**
     * Runs [block] while holding [name], waiting up to [wait] for whoever has it.
     * [atMost] has to outlast [block], or a second caller could get in.
     *
     * @throws LockBusyException when the lock did not come free in time
     */
    fun <T> withLock(name: String, atMost: Duration, wait: Duration, block: () -> T): T {
        val owner = UUID.randomUUID().toString()
        val giveUpAt = System.nanoTime() + wait.toNanos()
        while (!take(name, owner, clock.millis() + atMost.toMillis())) {
            if (System.nanoTime() >= giveUpAt) throw LockBusyException()
            Thread.sleep(POLL_MS)
        }
        return try {
            block()
        } finally {
            bestEffort("Releasing lock $name") {
                jdbc.update("DELETE FROM named_locks WHERE name = ? AND owner = ?", name, owner)
            }
        }
    }

    /**
     * True for the first caller in the current UTC-aligned [period], on any server; false for the
     * rest. Not released: it runs out when the period does.
     */
    fun claimPeriod(name: String, period: Duration): Boolean {
        val length = period.toMillis()
        return take(name, UUID.randomUUID().toString(), (clock.millis() / length + 1) * length)
    }

    private fun take(name: String, owner: String, until: Long): Boolean {
        val expiredTaken = jdbc.update(
            "UPDATE named_locks SET owner = ?, locked_until = ? WHERE name = ? AND locked_until <= ?",
            owner, until, name, clock.millis(),
        )
        return expiredTaken == 1 || jdbc.update(
            "INSERT INTO named_locks (name, owner, locked_until) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            name, owner, until,
        ) == 1
    }

    private companion object {
        const val POLL_MS = 100L
    }
}

/** Another request is still doing this very thing. Mapped to 409. */
class LockBusyException : RuntimeException("Still working on the previous request")
