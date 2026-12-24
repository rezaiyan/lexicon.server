package com.alirezaiyan.vokab.server.shared

import com.alirezaiyan.vokab.server.MutableClock
import com.alirezaiyan.vokab.server.TEST_NOW
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.time.Duration

@DataJpaTest
@ActiveProfiles("test")
class NamedLocksTest {

    @Autowired private lateinit var jdbc: JdbcTemplate

    private val clock = MutableClock(TEST_NOW)
    private val locks by lazy { NamedLocks(jdbc, clock) }

    private fun <T> locked(block: () -> T) = locks.withLock("l", Duration.ofMinutes(1), Duration.ZERO, block)

    @Test
    fun `a held lock keeps others out until it is released or expires`() {
        locked {
            assertThrows<LockBusyException> { locked { } }
            clock.advance(Duration.ofMinutes(2))
            assertEquals("in", locked { "in" })
        }
        assertEquals("again", locked { "again" })
    }

    @Test
    fun `a failure releases the lock`() {
        assertThrows<IllegalStateException> { locked { error("boom") } }
        assertEquals("in", locked { "in" })
    }

    @Test
    fun `a period is claimed once, the next one again`() {
        val halfHour = Duration.ofMinutes(30)

        assertTrue(locks.claimPeriod("job", halfHour))
        assertFalse(locks.claimPeriod("job", halfHour))
        clock.advance(halfHour)
        assertTrue(locks.claimPeriod("job", halfHour))
    }
}
