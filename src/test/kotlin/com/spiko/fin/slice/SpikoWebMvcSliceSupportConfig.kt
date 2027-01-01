package com.spiko.fin.slice

import com.spiko.fin.shared.config.JacksonConfig
import com.spiko.fin.shared.config.ObservabilityConfig
import com.spiko.fin.shared.config.RateLimitProperties
import com.spiko.fin.shared.config.SecurityConfig
import com.spiko.fin.shared.config.WebMvcConfig
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.GlobalExceptionHandler
import com.spiko.fin.shared.web.RateLimitDecision
import com.spiko.fin.shared.web.RateLimiter
import com.spiko.fin.shared.web.RateLimitingFilter
import com.spiko.fin.shared.web.RequestBodySizeLimitFilter
import com.spiko.fin.shared.web.RestAccessDeniedHandler
import com.spiko.fin.shared.web.RestAuthenticationEntryPoint
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException

class MutableStubRateLimiter : RateLimiter {
    var nextDecision: RateLimitDecision =
        RateLimitDecision(allowed = true, limit = 120L, remaining = 119L, retryAfterSeconds = 0L)
    var lastBucket: String? = null
    var lastClientKey: String? = null

    override fun evaluate(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision {
        lastBucket = bucket
        lastClientKey = clientKey
        return nextDecision.copy(limit = limit)
    }
}

/**
 * Shared WebMvc slice test configuration bundling security, JSON, error-handling, correlation,
 * rate-limiting, and MVC argument-resolver infrastructure for all `@WebMvcTest` suites.
 */
@TestConfiguration
@Import(
    SecurityConfig::class,
    WebMvcConfig::class,
    JacksonConfig::class,
    ObservabilityConfig::class,
    GlobalExceptionHandler::class,
    ApiErrorResponseWriter::class,
    RestAuthenticationEntryPoint::class,
    RestAccessDeniedHandler::class,
    CorrelationIdFilter::class,
    RequestBodySizeLimitFilter::class,
    RateLimitingFilter::class,
    AuditLogger::class,
)
class SpikoWebMvcSliceSupportConfig {
    @Bean
    @Primary
    fun stubJwtDecoder(): JwtDecoder = JwtDecoder { throw JwtException("Stub decoder") }

    @Bean
    @Primary
    fun stubRateLimiter(): MutableStubRateLimiter = MutableStubRateLimiter()

    @Bean
    @Primary
    fun fintechMetrics(): FintechMetrics = FintechMetrics(SimpleMeterRegistry())

    @Bean
    @Primary
    fun rateLimitProperties(): RateLimitProperties = RateLimitProperties(enabled = true)
}
