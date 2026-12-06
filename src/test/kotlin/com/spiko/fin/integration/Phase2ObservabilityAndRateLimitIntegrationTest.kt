package com.spiko.fin.integration

import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.RateLimiter
import com.spiko.fin.shared.web.RateLimitingFilter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import java.util.UUID

@DisplayName("Phase 2 End-to-End Integration Tests (Redis Lua Rate Limiter & Error Envelope)")
class Phase2ObservabilityAndRateLimitIntegrationTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var rateLimiter: RateLimiter

    @Test
    fun `unauthenticated request returns unified 401 ApiResponse JSON with X-Request-Id and RateLimit headers`() {
        val requestId = "req-int-${UUID.randomUUID()}"
        val (status, headers, body) =
            apiClient()
                .get()
                .uri("/api/v1/does-not-exist")
                .header(CorrelationIdFilter.HEADER_REQUEST_ID, requestId)
                .exchange { _, res ->
                    Triple(res.statusCode, res.headers, res.bodyTo(String::class.java))
                }

        assertThat(status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(headers.getFirst(CorrelationIdFilter.HEADER_REQUEST_ID)).isEqualTo(requestId)
        assertThat(headers.getFirst(RateLimitingFilter.HEADER_LIMIT)).isNotNull()
        assertThat(headers.getFirst(RateLimitingFilter.HEADER_REMAINING)).isNotNull()
        assertThat(body).contains("\"success\":false")
        assertThat(body).contains("\"code\":\"UNAUTHORIZED\"")
        assertThat(body).contains("\"retryable\":false")
        assertThat(body).contains("\"requestId\":\"$requestId\"")
    }

    @Test
    fun `RedisSlidingWindowRateLimiter enforces atomic window limits against real Redis 7`() {
        val uniqueClient = "client-${UUID.randomUUID()}"

        val first =
            rateLimiter.evaluate(bucket = "integration", clientKey = uniqueClient, limit = 2L, windowSeconds = 30L)
        val second =
            rateLimiter.evaluate(bucket = "integration", clientKey = uniqueClient, limit = 2L, windowSeconds = 30L)
        val third =
            rateLimiter.evaluate(bucket = "integration", clientKey = uniqueClient, limit = 2L, windowSeconds = 30L)

        assertThat(first.allowed).isTrue()
        assertThat(first.remaining).isEqualTo(1L)

        assertThat(second.allowed).isTrue()
        assertThat(second.remaining).isEqualTo(0L)

        assertThat(third.allowed).isFalse()
        assertThat(third.remaining).isEqualTo(0L)
        assertThat(third.retryAfterSeconds).isGreaterThanOrEqualTo(1L)
    }
}
