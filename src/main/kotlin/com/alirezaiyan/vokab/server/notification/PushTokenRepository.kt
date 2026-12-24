package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.user.User
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.*

interface ActiveToken {
    val token: String
    val userId: Long
    val platform: String
}

@Repository
@Suppress("TooManyFunctions") // one query per need of the push senders and the admin dashboard
interface PushTokenRepository : JpaRepository<PushToken, Long> {
    fun findByToken(token: String): Optional<PushToken>
    fun findByUserAndActiveTrue(user: User): List<PushToken>
    fun findByUser(user: User): List<PushToken>

    @Query(
        "SELECT p.token AS token, p.user.id AS userId, CAST(p.platform AS string) AS platform " +
            "FROM PushToken p WHERE p.active = true"
    )
    fun findActiveTokens(): List<ActiveToken>

    /**
     * First half of an upsert keyed on the unique `token`; always follow with [reassignToken].
     * Split from `ON CONFLICT ... DO UPDATE` so the SQL also runs on H2 (dev profile);
     * `DO NOTHING` + UPDATE is equally race-safe in PostgreSQL.
     */
    @Modifying
    @Query(
        """
        INSERT INTO push_tokens (user_id, token, platform, device_id, created_at, updated_at, active)
        VALUES (:userId, :token, :platform, :deviceId, NOW(), NOW(), true)
        ON CONFLICT DO NOTHING
        """,
        nativeQuery = true
    )
    fun insertTokenIfAbsent(
        @Param("userId") userId: Long,
        @Param("token") token: String,
        @Param("platform") platform: String,
        @Param("deviceId") deviceId: String?
    ): Int

    /** Second half of the upsert: the device's token now belongs to this user and is active. */
    @Modifying
    @Query(
        """
        UPDATE push_tokens
        SET user_id = :userId, platform = :platform, device_id = :deviceId, updated_at = NOW(), active = true
        WHERE token = :token
        """,
        nativeQuery = true
    )
    fun reassignToken(
        @Param("userId") userId: Long,
        @Param("token") token: String,
        @Param("platform") platform: String,
        @Param("deviceId") deviceId: String?
    ): Int

    /** Deactivates [token] only if it belongs to [userId]: a caller can't switch off someone else's device. */
    @Modifying
    @Query("UPDATE PushToken p SET p.active = false WHERE p.token = :token AND p.user.id = :userId")
    fun deactivateByUserIdAndToken(userId: Long, token: String): Int

    @Modifying
    @Query("UPDATE PushToken p SET p.active = false WHERE p.user = :user")
    fun deactivateAllByUser(user: User): Int

    /** Returns [platform, count] for active tokens, for the admin dashboard. */
    @Query("SELECT p.platform, COUNT(p) FROM PushToken p WHERE p.active = true GROUP BY p.platform")
    fun countActiveByPlatform(): List<Array<Any>>

    /** Active accounts with at least one active token: everyone a push can reach. */
    @Query("SELECT DISTINCT p.user.id FROM PushToken p WHERE p.active = true AND p.user.active = true")
    fun findReachableUserIds(): List<Long>
}
