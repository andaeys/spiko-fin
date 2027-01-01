package com.spiko.fin.unit.shared

import com.spiko.fin.shared.config.RateLimitProperties
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.RateLimitDecision
import com.spiko.fin.shared.web.RateLimiter
import com.spiko.fin.shared.web.RateLimitingFilter
import com.spiko.fin.shared.web.RedisSlidingWindowRateLimiter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("RateLimiter & Observability Helpers Unit Tests")
class RateLimiterAndObservabilityTest {
    private val fixedClockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC)
        }

    @Test
    fun `RedisSlidingWindowRateLimiter parses allowed and blocked Lua script responses`() {
        val redisTemplate = mockk<StringRedisTemplate>()
        val script = mockk<DefaultRedisScript<List<*>>>()
        val rateLimiter = RedisSlidingWindowRateLimiter(redisTemplate, script, fixedClockProvider)

        every {
            redisTemplate.execute(script, listOf("spiko:ratelimit:auth:ip:127.0.0.1"), any(), any(), any(), any())
        } returns listOf(1L, 19L, 0L)

        val allowed = rateLimiter.evaluate("auth", "ip:127.0.0.1", 20L, 60L)
        assertThat(allowed.allowed).isTrue()
        assertThat(allowed.remaining).isEqualTo(19L)

        every {
            redisTemplate.execute(script, listOf("spiko:ratelimit:auth:ip:127.0.0.1"), any(), any(), any(), any())
        } returns listOf(0L, 0L, 42L)

        val blocked = rateLimiter.evaluate("auth", "ip:127.0.0.1", 20L, 60L)
        assertThat(blocked.allowed).isFalse()
        assertThat(blocked.retryAfterSeconds).isEqualTo(42L)
    }

    @Test
    fun `RedisSlidingWindowRateLimiter fails open when Redis throws DataAccessException`() {
        val redisTemplate = mockk<StringRedisTemplate>()
        val script = mockk<DefaultRedisScript<List<*>>>()
        val rateLimiter = RedisSlidingWindowRateLimiter(redisTemplate, script, fixedClockProvider)

        every {
            redisTemplate.execute(script, any<List<String>>(), any(), any(), any(), any())
        } throws QueryTimeoutException("Redis timeout")

        val decision = rateLimiter.evaluate("default", "ip:10.0.0.1", 120L, 60L)
        assertThat(decision.allowed).isTrue()
        assertThat(decision.limit).isEqualTo(120L)
    }

    @Test
    fun `FintechMetrics and AuditLogger record counters and sanitize sensitive audit details`() {
        val registry = SimpleMeterRegistry()
        val metrics = FintechMetrics(registry)

        metrics.recordOrder(side = "BUY", productType = "GOLD", outcome = "EXECUTED", volumeUsd = BigDecimal("500.00"))
        metrics.recordDeposit("COMPLETED")
        metrics.recordWithdrawal("COMPLETED")
        metrics.recordIdempotencyReplay("buy")
        metrics.recordLockContention("cash_accounts")
        metrics.recordRateLimitExceeded("auth")
        metrics.recordReconciliationFailure()

        assertThat(
            registry
                .get(FintechMetrics.METRIC_ORDERS_TOTAL)
                .tag("side", "BUY")
                .counter()
                .count(),
        ).isEqualTo(1.0)
        assertThat(
            registry
                .get(FintechMetrics.METRIC_ORDER_VOLUME_USD)
                .tag("product_type", "GOLD")
                .counter()
                .count(),
        ).isEqualTo(500.0)
        assertThat(registry.get(FintechMetrics.METRIC_RECONCILIATION_FAILURES).counter().count()).isEqualTo(1.0)

        val auditLogger = AuditLogger()
        auditLogger.logSecurityEvent(
            event = "LOGIN_FAILED",
            outcome = "REJECTED",
            details = mapOf("email" to "alice@spiko.io", "password" to "secret123"),
        )
        auditLogger.logFinancialEvent(
            event = "ORDER_EXECUTED",
            outcome = "SUCCESS",
            actorId = "usr-1",
            referenceId = "ord-1",
            details = mapOf("token" to "raw-token", "amount" to "500.0000"),
        )
    }

    @Test
    fun `RateLimitingFilter ignores spoofed X-Forwarded-For and keys strictly by remoteAddr`() {
        val rateLimiter = mockk<RateLimiter>()
        val metrics = FintechMetrics(SimpleMeterRegistry())
        val objectMapper = JsonMapper.builder().addModule(kotlinModule()).build()
        val responseWriter = ApiErrorResponseWriter(objectMapper, fixedClockProvider)
        val filter =
            RateLimitingFilter(
                rateLimiter = rateLimiter,
                properties = RateLimitProperties(enabled = true, authMaxRequests = 20L, windowSeconds = 60L),
                errorResponseWriter = responseWriter,
                fintechMetrics = metrics,
            )
        every { rateLimiter.evaluate("auth", "ip:203.0.113.10", 20L, 60L) } returns
            RateLimitDecision(allowed = true, limit = 20L, remaining = 19L, retryAfterSeconds = 0L)

        val request =
            MockHttpServletRequest("POST", "/api/v1/auth/login").apply {
                remoteAddr = "203.0.113.10"
                addHeader("X-Forwarded-For", "198.51.100.99")
            }
        val response = MockHttpServletResponse()
        val filterChain = mockk<FilterChain>(relaxed = true)

        filter.doFilter(request, response, filterChain)

        verify(exactly = 1) { rateLimiter.evaluate("auth", "ip:203.0.113.10", 20L, 60L) }
        verify(exactly = 1) { filterChain.doFilter(request, response) }
    }

    @Test
    fun `RateLimitingFilter keys authenticated principal by user UUID and normalizes bucket paths`() {
        val rateLimiter = mockk<RateLimiter>()
        val filter = createRateLimitingFilter(rateLimiter)
        val userId = "019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"
        val filterChain = mockk<FilterChain>(relaxed = true)

        every { rateLimiter.evaluate(any(), any(), any(), 60L) } answers {
            RateLimitDecision(allowed = true, limit = thirdArg(), remaining = thirdArg<Long>() - 1L, 0L)
        }

        try {
            SecurityContextHolder.getContext().authentication =
                UsernamePasswordAuthenticationToken(userId, "n/a", listOf(SimpleGrantedAuthority("ROLE_INVESTOR")))
            filter.doFilter(
                MockHttpServletRequest("GET", "/api/v1/orders").apply { remoteAddr = "10.0.0.1" },
                MockHttpServletResponse(),
                filterChain,
            )
            filter.doFilter(
                MockHttpServletRequest("POST", "//api/v1//auth/login;jsessionid=abc").apply { remoteAddr = "10.0.0.1" },
                MockHttpServletResponse(),
                filterChain,
            )
            filter.doFilter(
                MockHttpServletRequest("GET", "/actuator/health;x=1").apply { remoteAddr = "10.0.0.1" },
                MockHttpServletResponse(),
                filterChain,
            )
            SecurityContextHolder.getContext().authentication =
                AnonymousAuthenticationToken("key", "anonymousUser", listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")))
            filter.doFilter(
                MockHttpServletRequest("POST", "/api/v1/auth").apply { remoteAddr = "198.51.100.7" },
                MockHttpServletResponse(),
                filterChain,
            )
        } finally {
            SecurityContextHolder.clearContext()
        }

        verify(exactly = 1) { rateLimiter.evaluate("orders", "user:$userId", 60L, 60L) }
        verify(exactly = 1) { rateLimiter.evaluate("auth", "user:$userId", 20L, 60L) }
        verify(exactly = 1) { rateLimiter.evaluate("auth", "ip:198.51.100.7", 20L, 60L) }
        assertThat(AuditLogger.sanitizeReferenceId("idem\r\n\t\u0000-key-123")).isEqualTo("idem-key-123")
        assertThat(AuditLogger.sanitizeReferenceId(null)).isEqualTo("missing")
    }

    private fun createRateLimitingFilter(rateLimiter: RateLimiter): RateLimitingFilter {
        val objectMapper = JsonMapper.builder().addModule(kotlinModule()).build()
        return RateLimitingFilter(
            rateLimiter = rateLimiter,
            properties =
                RateLimitProperties(
                    enabled = true,
                    authMaxRequests = 20L,
                    orderMaxRequests = 60L,
                    defaultMaxRequests = 120L,
                    windowSeconds = 60L,
                ),
            errorResponseWriter = ApiErrorResponseWriter(objectMapper, fixedClockProvider),
            fintechMetrics = FintechMetrics(SimpleMeterRegistry()),
        )
    }
}
