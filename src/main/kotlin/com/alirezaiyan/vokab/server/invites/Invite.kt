package com.alirezaiyan.vokab.server.invites

import com.alirezaiyan.vokab.server.shared.JpaEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant

@ConfigurationProperties(prefix = "app.invites")
data class InviteProperties(
    /** AI credits each of the two gets; 0 turns invites off and the app hides them. */
    var credits: Int = 0,
    /** Friends one learner is rewarded for, ever: what one person can earn with made-up accounts is capped. */
    var maxRewarded: Int = 10,
) {
    val enabled: Boolean get() = credits > 0
}

/** The code in a learner's invite link. */
@Entity
@Table(name = "invite_codes")
class InviteCode(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false, unique = true)
    val userId: Long,

    @Column(nullable = false, unique = true, length = 16)
    val code: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    /** Friends this learner was rewarded for, ever; kept here because a friend's invite goes with their account. */
    @Column(nullable = false)
    val rewarded: Int = 0,
) : JpaEntity<Long>()

/** [userId] joined through [inviterId]'s code. */
@Entity
@Table(name = "invites")
class Invite(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false, unique = true)
    val userId: Long,

    @Column(name = "inviter_id", nullable = false)
    val inviterId: Long,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    /** When both got their credits; null until the friend's first review. */
    @Column(name = "rewarded_at")
    val rewardedAt: Instant? = null,
) : JpaEntity<Long>()

interface InviteCodeRepository : JpaRepository<InviteCode, Long> {
    fun findByUserId(userId: Long): InviteCode?
    fun findByCode(code: String): InviteCode?

    /** Locked, so two friends reviewing at once can't both take the inviter's last reward. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM InviteCode c WHERE c.userId = :userId")
    fun findForUpdate(userId: Long): InviteCode?

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE InviteCode c SET c.rewarded = c.rewarded + 1 WHERE c.userId = :userId")
    fun countReward(userId: Long): Int
}

interface InviteRepository : JpaRepository<Invite, Long> {
    fun findByUserId(userId: Long): Invite?
    fun existsByUserId(userId: Long): Boolean
    fun countByInviterId(inviterId: Long): Int

    /**
     * 1 for the call that marks it, 0 when it was rewarded already or the inviter reached [max]. The
     * database checks the limit, so it holds even for an [InviteCode] loaded before the lock was taken.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE Invite i SET i.rewardedAt = :now WHERE i.id = :id AND i.rewardedAt IS NULL " +
            "AND (SELECT c.rewarded FROM InviteCode c WHERE c.userId = i.inviterId) < :max"
    )
    fun markRewarded(id: Long, max: Int, now: Instant): Int
}
