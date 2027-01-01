package com.spiko.fin.slice

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.GlobalExceptionHandler
import com.spiko.fin.shared.web.RequestBodySizeLimitFilter
import com.spiko.fin.shared.web.RestAccessDeniedHandler
import com.spiko.fin.shared.web.RestAuthenticationEntryPoint
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.web.servlet.resource.NoResourceFoundException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.nio.charset.StandardCharsets
import java.security.Principal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("Edge Security Regression Tests (Body Limits & Log Injection)")
class EdgeSecurityRegressionWebMvcTest {
    private val fixedClock =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC)
        }
    private val objectMapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val responseWriter = ApiErrorResponseWriter(objectMapper, fixedClock)

    @Test
    fun `RequestBodySizeLimitFilter rejects oversized Content-Length and streaming body with 413 PAYLOAD_TOO_LARGE`() {
        val filter = RequestBodySizeLimitFilter(errorResponseWriter = responseWriter, maxBytes = 16L)
        val chain = FilterChain { _, _ -> error("Chain must not be invoked when Content-Length exceeds limit") }

        val oversizedHeaderRequest =
            MockHttpServletRequest("POST", "/api/v1/orders/buy").apply {
                setContent("{\"payload\":\"12345678901234567890\"}".toByteArray(StandardCharsets.UTF_8))
            }
        val oversizedHeaderResponse = MockHttpServletResponse()
        filter.doFilter(oversizedHeaderRequest, oversizedHeaderResponse, chain)

        assertThat(oversizedHeaderResponse.status).isEqualTo(413)
        assertThat(oversizedHeaderResponse.contentAsString).contains("PAYLOAD_TOO_LARGE")

        // Streaming request without Content-Length header (contentLengthLong == -1)
        val streamingRequest =
            object : MockHttpServletRequest("POST", "/api/v1/orders/buy") {
                override fun getContentLengthLong(): Long = -1L
            }.apply {
                setContent("{\"data\":\"0123456789abcdef0123456789\"}".toByteArray(StandardCharsets.UTF_8))
            }
        val streamingResponse = MockHttpServletResponse()
        val consumingChain =
            FilterChain { req, _ ->
                req.inputStream.readAllBytes()
            }
        filter.doFilter(streamingRequest, streamingResponse, consumingChain)

        assertThat(streamingResponse.status).isEqualTo(413)
        assertThat(streamingResponse.contentAsString).contains("PAYLOAD_TOO_LARGE")
    }

    @Test
    fun `RestAuthenticationEntryPoint and RestAccessDeniedHandler strip CRLF and ANSI before logging`() {
        val logger = LoggerFactory.getLogger("com.spiko.fin.audit") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val auditLogger = AuditLogger()
            val entryPoint = RestAuthenticationEntryPoint(responseWriter, auditLogger)
            val deniedHandler = RestAccessDeniedHandler(responseWriter, auditLogger)
            val maliciousPath = "/api/v1/secret\u001B[31m\r\nINFO injected=401"

            entryPoint.commence(
                MockHttpServletRequest("GET", maliciousPath),
                MockHttpServletResponse(),
                BadCredentialsException("nope"),
            )
            deniedHandler.handle(
                MockHttpServletRequest("POST", maliciousPath).apply {
                    userPrincipal = Principal { "usr-1\r\nadmin" }
                },
                MockHttpServletResponse(),
                AccessDeniedException("denied"),
            )

            assertThat(appender.list).hasSize(2)
            appender.list.forEach { event ->
                val msg = event.formattedMessage
                assertThat(msg).doesNotContain("\r")
                assertThat(msg).doesNotContain("\n")
                assertThat(msg).doesNotContain("\u001B")
            }
        } finally {
            logger.detachAppender(appender)
        }
    }

    @Test
    fun `GlobalExceptionHandler strips CRLF and ANSI from 404 resourcePath before logging`() {
        val logger = LoggerFactory.getLogger(GlobalExceptionHandler::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val handler = GlobalExceptionHandler(responseWriter, FintechMetrics(SimpleMeterRegistry()))
            val malicious = "api/v1/missing\u001B[31m\r\nINFO injected=404"
            val response = handler.handleNotFound(NoResourceFoundException(HttpMethod.GET, malicious, malicious))

            assertThat(response.statusCode.value()).isEqualTo(404)
            assertThat(appender.list).hasSize(1)
            val msg = appender.list.single().formattedMessage
            assertThat(msg).doesNotContain("\r")
            assertThat(msg).doesNotContain("\n")
            assertThat(msg).doesNotContain("\u001B")
        } finally {
            logger.detachAppender(appender)
        }
    }
}
