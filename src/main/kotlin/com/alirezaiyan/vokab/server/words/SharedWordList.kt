package com.alirezaiyan.vokab.server.words

import com.alirezaiyan.vokab.server.shared.JpaEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/** A tag shared as a link: a snapshot of its name and words, open to anyone who has [token]. */
@Entity
@Table(name = "shared_word_lists")
class SharedWordList(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Column(name = "tag_id", nullable = false, unique = true)
    val tagId: Long,

    @Column(nullable = false, unique = true, length = 32)
    val token: String,

    @Column(nullable = false, length = 100)
    var name: String,

    /** JSON array of [SharedWordDto]. */
    @Column(nullable = false, columnDefinition = "TEXT")
    var words: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
) : JpaEntity<Long>()

interface SharedWordListRepository : JpaRepository<SharedWordList, Long> {
    fun findByTagIdAndUserId(tagId: Long, userId: Long): SharedWordList?
    fun findByToken(token: String): SharedWordList?
}
