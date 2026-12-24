package com.alirezaiyan.vokab.server.shared

import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RequestSizeLimitFilterTest {

    private val filter = RequestSizeLimitFilter()
    private val max = MAX_REQUEST_BYTES.toInt()

    /** [declared] false is a chunked request: the client never says how long the body is. */
    private fun request(size: Int, declared: Boolean) =
        object : MockHttpServletRequest("POST", "/api/v1/webhooks/revenuecat") {
            override fun getContentLengthLong(): Long = if (declared) super.getContentLengthLong() else -1
        }.apply { setContent(ByteArray(size)) }

    @Test
    fun `a declared oversized body is refused before anything reads it`() {
        val response = MockHttpServletResponse()
        var reached = false

        filter.doFilter(request(max + 1, declared = true), response) { _, _ -> reached = true }

        assertEquals(413, response.status)
        assertFalse(reached)
    }

    @Test
    fun `an oversized body of unknown length stops at the limit`() {
        val error = assertThrows<ResponseStatusException> {
            filter.doFilter(request(max + 1, declared = false), MockHttpServletResponse()) { req, _ ->
                (req as HttpServletRequest).inputStream.readAllBytes()
            }
        }

        assertEquals(413, error.statusCode.value())
    }

    @Test
    fun `a body at the limit passes either way`() {
        for (declared in listOf(true, false)) {
            var read = 0
            filter.doFilter(request(max, declared), MockHttpServletResponse()) { req, _ ->
                read = (req as HttpServletRequest).inputStream.readAllBytes().size
            }
            assertEquals(max, read)
        }
    }
}
