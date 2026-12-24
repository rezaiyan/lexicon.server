package com.alirezaiyan.vokab.server.shared

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.server.ResponseStatusException
import java.io.BufferedReader
import java.io.InputStreamReader

/** Largest request body accepted. Photos (base64) and avatars (6 MB with multipart) stay below it. */
const val MAX_REQUEST_BYTES = 10L * 1024 * 1024

/**
 * Answers 413 to bodies over [MAX_REQUEST_BYTES]. Tomcat only limits forms, and controllers read a JSON or
 * raw body into memory before any check of theirs runs, so one huge anonymous request could take the
 * server down. A body without a declared length is counted while it is read.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1) // right after AccessLogFilter, so refusals are logged
class RequestSizeLimitFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (request.contentLengthLong > MAX_REQUEST_BYTES) {
            response.status = HttpStatus.CONTENT_TOO_LARGE.value()
            response.contentType = "application/json"
            response.writer.write("""{"success":false,"message":"$TOO_LARGE"}""")
            return
        }
        chain.doFilter(if (request.contentLengthLong < 0) LimitedRequest(request) else request, response)
    }

    private class LimitedRequest(request: HttpServletRequest) : HttpServletRequestWrapper(request) {
        private val limited by lazy { LimitedStream(request.inputStream) }

        override fun getInputStream(): ServletInputStream = limited

        override fun getReader(): BufferedReader =
            BufferedReader(InputStreamReader(limited, characterEncoding ?: Charsets.UTF_8.name()))
    }

    private class LimitedStream(private val source: ServletInputStream) : ServletInputStream() {
        private var total = 0L

        override fun read(): Int = source.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, len).also { count(it) }

        private fun count(read: Int) {
            if (read > 0) total += read
            // Not an IOException: message converters would turn that into a 400
            if (total > MAX_REQUEST_BYTES) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, TOO_LARGE)
        }

        override fun isFinished(): Boolean = source.isFinished
        override fun isReady(): Boolean = source.isReady
        override fun setReadListener(listener: ReadListener?) = source.setReadListener(listener)
        override fun close() = source.close()
    }

    private companion object {
        const val TOO_LARGE = "Request body is too large"
    }
}
