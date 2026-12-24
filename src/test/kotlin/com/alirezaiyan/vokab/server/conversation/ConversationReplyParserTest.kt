package com.alirezaiyan.vokab.server.conversation

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConversationReplyParserTest {

    @Test
    fun `json reply with correction is read`() {
        val reply = ConversationReplyParser.parseReply(
            """{"reply": "Gern!", "correction": {"original": "ich gehen", "corrected": "ich gehe", "note": "verb form"}}""",
        )

        assertEquals("Gern!", reply?.reply)
        assertEquals(CorrectionDto("ich gehen", "ich gehe", "verb form"), reply?.correction)
    }

    @Test
    fun `json inside prose and a code fence is read`() {
        val reply = ConversationReplyParser.parseReply("Sure:\n```json\n{\"reply\": \"Hola\", \"correction\": null}\n```")

        assertEquals("Hola", reply?.reply)
        assertNull(reply?.correction)
    }

    @Test
    fun `plain text falls back to the whole answer`() {
        assertEquals("Bonjour ! Ça va ?", ConversationReplyParser.parseReply("Bonjour ! Ça va ?")?.reply)
    }

    @Test
    fun `stage directions markdown and emoji are removed for speech`() {
        val reply = ConversationReplyParser.parseReply("""{"reply": "*smiles* **Hallo** (laughs) 😀 wie geht's?"}""")

        assertEquals("Hallo wie geht's?", reply?.reply)
    }

    @Test
    fun `nothing speakable gives null`() {
        assertNull(ConversationReplyParser.parseReply("""{"reply": "(nods)"}"""))
    }

    @Test
    fun `correction identical to the original is dropped`() {
        val reply = ConversationReplyParser.parseReply(
            """{"reply": "Ok", "correction": {"original": "Danke", "corrected": "danke", "note": ""}}""",
        )

        assertNull(reply?.correction)
    }

    @Test
    fun `recap drops incomplete and duplicate words`() {
        val recap = ConversationReplyParser.parseRecap(
            """{"summary": "Good chat.", "mistakes": [{"original": "a", "corrected": "b", "note": "n"}],
               "newWords": [{"term": "die Rechnung", "translation": "the bill"}, {"term": "", "translation": "x"},
                            {"term": "Die Rechnung", "translation": "bill"}]}""",
        )

        assertEquals("Good chat.", recap?.summary)
        assertEquals(1, recap?.mistakes?.size)
        assertEquals(listOf(RecapWordDto("die Rechnung", "the bill")), recap?.newWords)
    }

    @Test
    fun `unreadable recap gives null`() {
        assertNull(ConversationReplyParser.parseRecap("no json here"))
    }

    @Test
    fun `broken json still yields only the spoken reply`() {
        // Seen in production: two alternatives joined with "or" made the JSON invalid.
        val raw = """{"reply": "Super, jeden Freitag ist gut!", "correction": """ +
            """{"original": "jede Woche um Freitag", "corrected": "jeden Freitag" or "am Freitag"}}"""

        assertEquals("Super, jeden Freitag ist gut!", ConversationReplyParser.parseReply(raw)?.reply)
    }

    @Test
    fun `review without patterns remembers its mistakes`() {
        // Seen in production: mistakes listed, wrongPatterns left out, so nothing was remembered.
        val review = ConversationReplyParser.parseReview(
            """{"summary": "Ok.", "mistakes": [{"original": "jede Freitag", "corrected": "jeden Freitag",
                "note": "Freitag is masculine. Use jeden."}]}""",
        )

        val mistake = review?.lessons?.wrong?.single()
        assertEquals("Freitag is masculine", mistake?.pattern)
        assertEquals("jede Freitag -> jeden Freitag", mistake?.example)
    }

    @Test
    fun `json without a readable reply is never spoken`() {
        assertNull(ConversationReplyParser.parseReply("""{"correction": {"original": "a" or "b"}}"""))
    }

    @Test
    fun `a correction that only repairs misheard speech is dropped and a real one is kept`() {
        fun parse(heard: String) = ConversationReplyParser.parseReply(
            """{"heard": "$heard", "reply": "Schön!", "correction":
                {"original": "auf den Mark gehen", "corrected": "Ich bin gegangen.", "note": "x", "spoken": false}}""",
        )

        assertNull(parse("Gestern: ich bin gegangen")?.correction)
        assertEquals("Ich bin gegangen.", parse("Gestern ich habe gegangen")?.correction?.corrected)
    }

    @Test
    fun `a long reply is spoken to its last word`() {
        val reply = "Das ist eine lange Antwort mit vielen Wörtern. ".repeat(15).trim()

        assertEquals(reply, ConversationReplyParser.parseReply("""{"reply": "$reply"}""")?.reply)
    }
}
