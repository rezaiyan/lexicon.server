package com.alirezaiyan.vokab.server.words

import com.alirezaiyan.vokab.server.shared.AppProperties
import com.alirezaiyan.vokab.server.shared.UserFacingException
import com.alirezaiyan.vokab.server.shared.randomToken
import com.alirezaiyan.vokab.server.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.Instant

/** Most words one link carries; a longer tag shares its newest ones. */
const val MAX_SHARED_WORDS = 500

private const val TOKEN_BYTES = 12

/**
 * Shares a tag as a public link. Only terms, translations and languages leave the account: never notes,
 * progress or who shared it. Sharing again keeps the link and refreshes what it shows.
 */
@Service
class SharedListService(
    private val sharedLists: SharedWordListRepository,
    private val tagRepository: TagRepository,
    private val userRepository: UserRepository,
    private val appProperties: AppProperties,
    private val clock: Clock,
) {
    private val mapper = jacksonObjectMapper()

    @Transactional
    fun share(userId: Long, tagId: Long): ShareLinkDto {
        val tag = tagRepository.findByIdAndUser(tagId, userRepository.getReferenceById(userId))
            ?: throw NoSuchElementException("Tag not found")
        val words = tag.words.sortedWith(compareBy({ it.createdAt }, { it.id })).takeLast(MAX_SHARED_WORDS)
            .map { SharedWordDto(it.originalWord, it.translation, it.sourceLanguage, it.targetLanguage) }
        if (words.isEmpty()) throw UserFacingException("Add words to this tag before sharing it")

        val now = Instant.now(clock)
        val json = mapper.writeValueAsString(words)
        val list = sharedLists.findByTagIdAndUserId(tagId, userId)?.apply {
            name = tag.name
            this.words = json
            updatedAt = now
        } ?: SharedWordList(
            userId = userId, tagId = tagId, token = randomToken(TOKEN_BYTES), name = tag.name,
            words = json, createdAt = now, updatedAt = now,
        )
        return sharedLists.save(list).toLink(words.size)
    }

    /** The tag's link, or null when it isn't shared. */
    @Transactional(readOnly = true)
    fun link(userId: Long, tagId: Long): ShareLinkDto? =
        sharedLists.findByTagIdAndUserId(tagId, userId)?.let { it.toLink(it.wordList().size) }

    /** The link stops working at once; sharing again makes a new one. */
    @Transactional
    fun stopSharing(userId: Long, tagId: Long) {
        sharedLists.findByTagIdAndUserId(tagId, userId)?.let(sharedLists::delete)
    }

    /** What anyone with the link sees; null for a link that never existed or was stopped. */
    @Transactional(readOnly = true)
    fun open(token: String): SharedListDto? =
        sharedLists.findByToken(token)?.let { SharedListDto(name = it.name, words = it.wordList()) }

    private fun SharedWordList.wordList(): List<SharedWordDto> = mapper.readValue(words)

    private fun SharedWordList.toLink(wordCount: Int) = ShareLinkDto(
        url = "${appProperties.links.baseUrl}$SHARED_LIST_PATH/$token",
        wordCount = wordCount,
    )
}

/** Public page of a shared list; the app and the web app open the same address. */
const val SHARED_LIST_PATH = "/l"

data class ShareLinkDto(val url: String, val wordCount: Int)

data class SharedListDto(val name: String, val words: List<SharedWordDto>)

/** Languages as on [WordDto]: [targetLanguage] is the one being learned, so [originalWord] is written in it. */
data class SharedWordDto(
    val originalWord: String,
    val translation: String,
    val sourceLanguage: String,
    val targetLanguage: String,
)
