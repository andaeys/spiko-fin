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
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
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
 * HTTP rate limiting filter emitting X-RateLimit-* headers and unified 429 ApiResponse + Retry-After.
 * Registered inside [com.spiko.fin.shared.config.SecurityConfig] after Bearer JWT authentication so
 * authenticated requests are keyed by verified principal UUID rather than source IP.
 */
@Component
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
        val path = normalizePath(request)
        return EXEMPT_PREFIXES.any { prefix -> path == prefix || path.startsWith("$prefix/") }
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val (bucket, limit) = resolveBucketAndLimit(normalizePath(request))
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

    private fun normalizePath(request: HttpServletRequest): String {
        val rawUri = request.requestURI.orEmpty()
        val contextPath = request.contextPath.orEmpty()
        val withoutContext =
            if (contextPath.isNotEmpty() && rawUri.startsWith(contextPath)) {
                rawUri.removePrefix(contextPath)
            } else {
                rawUri
            }
        val pathOnly = withoutContext.substringBefore('?').substringBefore('#')
        val segments =
            pathOnly
                .split('/')
                .map { it.substringBefore(';') }
                .filter { it.isNotEmpty() }
        return if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}"
    }

    private fun resolveBucketAndLimit(path: String): Pair<String, Long> =
        when {
            path == PREFIX_AUTH || path.startsWith("$PREFIX_AUTH/") -> BUCKET_AUTH to properties.authMaxRequests
            path == PREFIX_ORDERS || path.startsWith("$PREFIX_ORDERS/") -> BUCKET_ORDERS to properties.orderMaxRequests
            else -> BUCKET_DEFAULT to properties.defaultMaxRequests
        }

    private fun resolveClientKey(request: HttpServletRequest): String {
        val securityPrincipal =
            SecurityContextHolder
                .getContext()
                .authentication
                ?.takeIf { it.isAuthenticated && it !is AnonymousAuthenticationToken }
                ?.name
                ?.takeIf { it.isNotBlank() }
        val requestPrincipal =
            request.userPrincipal
                ?.takeIf { it !is AnonymousAuthenticationToken }
                ?.name
                ?.takeIf { it.isNotBlank() }
        val principal = securityPrincipal ?: requestPrincipal
        val remoteIp = request.remoteAddr?.takeIf { it.isNotBlank() } ?: "unknown"
        return if (principal != null) "user:$principal" else "ip:$remoteIp"
    }

    companion object {
        const val HEADER_LIMIT = "X-RateLimit-Limit"
        const val HEADER_REMAINING = "X-RateLimit-Remaining"
        const val HEADER_RETRY_AFTER = "Retry-After"
        private const val BUCKET_AUTH = "auth"
        private const val BUCKET_ORDERS = "orders"
        private const val BUCKET_DEFAULT = "default"
        private const val PREFIX_AUTH = "/api/v1/auth"
        private const val PREFIX_ORDERS = "/api/v1/orders"

        private val EXEMPT_PREFIXES =
            listOf(
                "/actuator/health",
                "/v3/api-docs",
                "/swagger-ui",
                "/swagger-ui.html",
            )
    }
}
