package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.PayloadTooLargeException
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Enforces a strict maximum request body byte budget before Spring Security/MVC parses payloads,
 * rejecting both oversized declared Content-Length headers and chunked/streaming bodies with 413.
 */
@Component
class RequestBodySizeLimitFilter(
    private val errorResponseWriter: ApiErrorResponseWriter,
    @Value("\${spiko.security.http.max-request-body-bytes:$DEFAULT_MAX_REQUEST_BODY_BYTES}")
    private val maxBytes: Long = DEFAULT_MAX_REQUEST_BODY_BYTES,
) : OncePerRequestFilter() {
    private val log = KotlinLogging.logger {}

    init {
        require(maxBytes > 0L) { "spiko.security.http.max-request-body-bytes must be strictly positive." }
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (request.contentLengthLong > maxBytes) {
            writePayloadTooLarge(response)
            return
        }

        val wrappedRequest = BoundedBodyHttpServletRequest(request, maxBytes)
        try {
            filterChain.doFilter(wrappedRequest, response)
        } catch (ex: PayloadTooLargeException) {
            log.warn { "Rejected oversized streaming request body: ${ex.message}" }
            if (!response.isCommitted) {
                writePayloadTooLarge(response)
            }
        }
    }

    private fun writePayloadTooLarge(response: HttpServletResponse) {
        errorResponseWriter.writeError(
            response = response,
            errorCode = ErrorCode.PAYLOAD_TOO_LARGE,
        )
    }

    private class BoundedBodyHttpServletRequest(
        request: HttpServletRequest,
        private val maxBytes: Long,
    ) : HttpServletRequestWrapper(request) {
        private var boundedStream: BoundedServletInputStream? = null

        override fun getInputStream(): ServletInputStream =
            boundedStream ?: BoundedServletInputStream(super.getInputStream(), maxBytes).also {
                boundedStream = it
            }

        override fun getReader(): BufferedReader {
            val charset =
                characterEncoding?.let { encoding ->
                    runCatching { charset(encoding) }.getOrNull()
                } ?: StandardCharsets.UTF_8
            return BufferedReader(InputStreamReader(inputStream, charset))
        }
    }

    private class BoundedServletInputStream(
        private val delegate: ServletInputStream,
        private val maxBytes: Long,
    ) : ServletInputStream() {
        private var bytesRead: Long = 0L

        override fun read(): Int {
            val value = delegate.read()
            if (value != END_OF_STREAM) {
                incrementAndCheck(1L)
            }
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val count = delegate.read(b, off, len)
            if (count > 0) {
                incrementAndCheck(count.toLong())
            }
            return count
        }

        override fun isFinished(): Boolean = delegate.isFinished

        override fun isReady(): Boolean = delegate.isReady

        override fun setReadListener(readListener: ReadListener?) = delegate.setReadListener(readListener)

        override fun close() = delegate.close()

        private fun incrementAndCheck(delta: Long) {
            bytesRead += delta
            if (bytesRead > maxBytes) {
                throw PayloadTooLargeException()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_REQUEST_BODY_BYTES = 1_048_576L
        private const val END_OF_STREAM = -1
    }
}
