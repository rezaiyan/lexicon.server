package com.alirezaiyan.vokab.server.words

import com.alirezaiyan.vokab.server.TestUserHelper
import com.alirezaiyan.vokab.server.shared.UserFacingException
import com.alirezaiyan.vokab.server.user.User
import com.alirezaiyan.vokab.server.user.requireId
import jakarta.persistence.EntityManager
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.annotation.Transactional

/** Sharing a tag end to end, down to what a stranger sees behind the link. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedListTest {

    @Autowired lateinit var service: SharedListService
    @Autowired lateinit var tags: TagRepository
    @Autowired lateinit var words: WordRepository
    @Autowired lateinit var users: TestUserHelper
    @Autowired lateinit var entityManager: EntityManager
    @Autowired lateinit var mockMvc: MockMvc

    private lateinit var owner: User
    private lateinit var stranger: User

    @BeforeAll
    fun createUsers() {
        owner = users.saveAndCommit(User(email = "sharer@test.com", name = "Sharer Person"))
        stranger = users.saveAndCommit(User(email = "stranger@test.com", name = "Stranger"))
    }

    @AfterAll
    fun deleteUsers() {
        users.deleteByEmail("sharer@test.com")
        users.deleteByEmail("stranger@test.com")
    }

    private fun tagWith(name: String, vararg terms: Pair<String, String>): Long {
        val tag = tags.save(Tag(user = owner, name = name))
        addWords(tag, *terms)
        return requireNotNull(tag.id)
    }

    private fun addWords(tag: Tag, vararg terms: Pair<String, String>) {
        terms.forEach { (term, translation) ->
            words.save(
                Word(
                    user = owner, originalWord = term, translation = translation, description = "my private note",
                    sourceLanguage = "en", targetLanguage = "de", tags = mutableSetOf(tag),
                ),
            )
        }
        entityManager.flush()
        entityManager.clear()
    }

    private fun token(link: ShareLinkDto) = link.url.substringAfterLast('/')

    @Test
    fun `a shared tag opens for anyone without its notes or its owner`() {
        val link = service.share(owner.requireId(), tagWith("Restaurant", "die Rechnung" to "the bill"))

        mockMvc.perform(get("/api/v1/shared-lists/${token(link)}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("Restaurant"))
            .andExpect(jsonPath("$.data.words[0].originalWord").value("die Rechnung"))
            .andExpect(jsonPath("$.data.words[0].targetLanguage").value("de"))
            .andExpect(content().string(not(containsString("private note"))))
            .andExpect(content().string(not(containsString("Sharer"))))
    }

    @Test
    fun `later words stay private until the tag is shared again under the same link`() {
        val tagId = tagWith("Travel", "der Zug" to "the train")
        val link = service.share(owner.requireId(), tagId)
        addWords(tags.getReferenceById(tagId), "der Hafen" to "the harbour")
        assertEquals(1, service.open(token(link))?.words?.size)

        val again = service.share(owner.requireId(), tagId)

        assertEquals(link.url, again.url)
        assertEquals(2, service.open(token(link))?.words?.size)
    }

    @Test
    fun `a stopped link is gone, and the tag gets a new one next time`() {
        val tagId = tagWith("Work", "das Büro" to "the office")
        val link = service.share(owner.requireId(), tagId)

        service.stopSharing(owner.requireId(), tagId)
        entityManager.flush()

        assertNull(service.link(owner.requireId(), tagId))
        mockMvc.perform(get("/api/v1/shared-lists/${token(link)}")).andExpect(status().isNotFound)
        mockMvc.perform(get("/l/${token(link)}")).andExpect(status().isNotFound)
        assertEquals(false, service.share(owner.requireId(), tagId).url == link.url)
    }

    @Test
    fun `deleting the tag ends the link`() {
        val tagId = tagWith("Old", "alt" to "old")
        val link = service.share(owner.requireId(), tagId)
        entityManager.flush()

        entityManager.createNativeQuery("DELETE FROM word_tags WHERE tag_id = $tagId").executeUpdate()
        entityManager.createNativeQuery("DELETE FROM tags WHERE id = $tagId").executeUpdate()
        entityManager.clear()

        assertNull(service.open(token(link)))
    }

    @Test
    fun `only the owner shares, reads the link of or stops a tag`() {
        val tagId = tagWith("Mine", "mein" to "mine")
        val link = service.share(owner.requireId(), tagId)

        assertThrows<NoSuchElementException> { service.share(stranger.requireId(), tagId) }
        assertNull(service.link(stranger.requireId(), tagId))
        service.stopSharing(stranger.requireId(), tagId)

        assertEquals("Mine", service.open(token(link))?.name)
    }

    @Test
    fun `an empty tag can't be shared`() {
        assertThrows<UserFacingException> { service.share(owner.requireId(), tagWith("Empty")) }
    }

    @Test
    fun `the page escapes learners' text and allows no script`() {
        val link = service.share(
            owner.requireId(), tagWith("<script>alert(1)</script>", "\"><img src=x onerror=alert(1)>" to "\$title __BODY__"),
        )

        mockMvc.perform(get("/l/${token(link)}"))
            .andExpect(status().isOk)
            .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")))
            .andExpect(content().string(not(containsString("<script"))))
            .andExpect(content().string(not(containsString("<img src=x"))))
            .andExpect(content().string(containsString("&lt;script&gt;")))
            .andExpect(content().string(containsString("\$title __BODY__")))
    }

    @Test
    fun `the page speaks the visitor's language and leads to their platform`() {
        val link = service.share(owner.requireId(), tagWith("Essen", "das Brot" to "bread", "die Milch" to "milk"))
        fun page(agent: String) = mockMvc.perform(
            get("/l/${token(link)}").header(HttpHeaders.USER_AGENT, agent).header(HttpHeaders.ACCEPT_LANGUAGE, "de-AT,en;q=0.5"),
        ).andExpect(status().isOk)

        page("Mozilla/5.0 (Linux; Android 16)")
            .andExpect(content().string(containsString("2 Wörter zum Lernen")))
            .andExpect(content().string(containsString("<summary lang=\"de\" dir=\"auto\">das Brot")))
            .andExpect(content().string(containsString("intent://lexicon.alirezaiyan.com/l/${token(link)}#Intent;scheme=https")))
        page("Mozilla/5.0 (iPhone; CPU iPhone OS 19_0)")
            .andExpect(content().string(containsString("https://apps.apple.com/app/id6753774009")))
        page("Mozilla/5.0 (Macintosh)")
            .andExpect(content().string(containsString("/?open=%2Fl%2F${token(link)}")))
    }

    @Test
    fun `sharing needs a sign-in`() {
        mockMvc.perform(get("/api/v1/tags/1/share")).andExpect(status().is4xxClientError)
    }
}
