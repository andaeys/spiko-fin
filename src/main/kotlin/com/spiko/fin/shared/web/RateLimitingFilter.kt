package com.spiko.fin.shared.web

import com.spiko.fin.shared.config.RateLimitProperties
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.observability.FintechMetrics
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

data class RateLimitDecision(
    val allowed: Boolean,
    val limit: Long,
    val remaining: Long,
    val retryAfterSeconds: Long,
)

interface RateLimiter {
    fun evaluate(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision
}

/**
 * Atomic Redis Lua sliding-window rate limiter.
 * Uses a single server-side Lua script so ZREMRANGEBYSCORE + ZCARD + ZADD + PEXPIRE execute atomically.
 */
@Component
class RedisSlidingWindowRateLimiter(
    private val redisTemplate: StringRedisTemplate,
    private val rateLimitScript: DefaultRedisScript<List<*>>,
    private val clockProvider: ClockProvider,
) : RateLimiter {
    private val log = KotlinLogging.logger {}

    override fun evaluate(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision {
        val nowMillis = clockProvider.now().toEpochMilli()
        val windowMillis = windowSeconds * MILLIS_PER_SECOND
        val redisKey = "spiko:ratelimit:$bucket:$clientKey"
        val member = "$nowMillis:${UuidV7.next()}"

        return try {
            val result =
                redisTemplate.execute(
                    rateLimitScript,
                    listOf(redisKey),
                    nowMillis.toString(),
                    windowMillis.toString(),
                    limit.toString(),
                    member,
                )
            parseDecision(result, limit)
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Rate limiter Redis unavailable for bucket=$bucket; failing open." }
            RateLimitDecision(allowed = true, limit = limit, remaining = limit, retryAfterSeconds = 0)
        }
    }

    private fun parseDecision(
        result: List<*>?,
        limit: Long,
    ): RateLimitDecision {
        if (result == null || result.size < EXPECTED_RESULT_SIZE) {
            return RateLimitDecision(allowed = true, limit = limit, remaining = limit, retryAfterSeconds = 0)
        }
        val allowed = (result[INDEX_ALLOWED] as? Number)?.toLong() == 1L
        val remaining = (result[INDEX_REMAINING] as? Number)?.toLong() ?: 0L
        val retryAfter = (result[INDEX_RETRY_AFTER] as? Number)?.toLong() ?: 1L
        return RateLimitDecision(
            allowed = allowed,
            limit = limit,
            remaining = remaining.coerceAtLeast(0L),
            retryAfterSeconds = retryAfter.coerceAtLeast(0L),
        )
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1000L
        private const val EXPECTED_RESULT_SIZE = 3
        private const val INDEX_ALLOWED = 0
        private const val INDEX_REMAINING = 1
        private const val INDEX_RETRY_AFTER = 2
    }
}

/**
 * Edge HTTP rate limiting filter emitting X-RateLimit-* headers and unified 429 ApiResponse + Retry-After.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class RateLimitingFilter(
    private val rateLimiter: RateLimiter,
    private val properties: RateLimitProperties,
    private val errorResponseWriter: ApiErrorResponseWriter,
    private val fintechMetrics: FintechMetrics,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        if (!properties.enabled) {
            return true
        }
        val path = request.requestURI
        return EXEMPT_PREFIXES.any { prefix -> path.startsWith(prefix) }
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val (bucket, limit) = resolveBucketAndLimit(request.requestURI)
        val clientKey = resolveClientKey(request)
        val decision = rateLimiter.evaluate(bucket, clientKey, limit, properties.windowSeconds)

        response.setHeader(HEADER_LIMIT, decision.limit.toString())
        response.setHeader(HEADER_REMAINING, decision.remaining.toString())

        if (!decision.allowed) {
            fintechMetrics.recordRateLimitExceeded(bucket)
            val retryAfter = decision.retryAfterSeconds.coerceAtLeast(1L).toString()
            errorResponseWriter.writeError(
                response = response,
                errorCode = ErrorCode.RATE_LIMIT_EXCEEDED,
                extraHeaders = mapOf(HEADER_RETRY_AFTER to retryAfter),
            )
            return
        }

        filterChain.doFilter(request, response)
    }

    private fun resolveBucketAndLimit(path: String): Pair<String, Long> =
        when {
            path.startsWith("/api/v1/auth/") -> BUCKET_AUTH to properties.authMaxRequests
            path.startsWith("/api/v1/orders/") -> BUCKET_ORDERS to properties.orderMaxRequests
            else -> BUCKET_DEFAULT to properties.defaultMaxRequests
        }

    private fun resolveClientKey(request: HttpServletRequest): String {
        val principal = request.userPrincipal?.name?.takeIf { it.isNotBlank() }
        if (principal != null) {
            return "user:$principal"
        }
        val forwardedFor =
            request
                .getHeader(HEADER_FORWARDED_FOR)
                ?.split(",")
                ?.firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        val remoteIp = forwardedFor ?: request.remoteAddr ?: "unknown"
        return "ip:$remoteIp"
    }

    companion object {
        const val HEADER_LIMIT = "X-RateLimit-Limit"
        const val HEADER_REMAINING = "X-RateLimit-Remaining"
        const val HEADER_RETRY_AFTER = "Retry-After"
        private const val HEADER_FORWARDED_FOR = "X-Forwarded-For"
        private const val BUCKET_AUTH = "auth"
        private const val BUCKET_ORDERS = "orders"
        private const val BUCKET_DEFAULT = "default"

        private val EXEMPT_PREFIXES =
            listOf(
                "/actuator/health",
                "/v3/api-docs",
                "/swagger-ui",
            )
    }
}
