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
import org.springframework.web.util.ServletRequestPathUtils
import org.springframework.web.util.UriUtils
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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

    /**
     * Evaluates a request strictly against a process-local bounded limiter without writing to Redis.
     * Defaults to [evaluate] for backward compatibility with existing stubs/fakes.
     */
    fun evaluateLocal(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision = evaluate(bucket, clientKey, limit, windowSeconds)
}

/**
 * Virtual-thread-safe bounded in-memory sliding-window rate limiter backed by a [ReentrantLock]
 * and an access-ordered LRU [LinkedHashMap] capped at [maxKeys] keys.
 */
class BoundedInMemoryRateLimiter(
    private val clockProvider: ClockProvider,
    private val maxKeys: Int = DEFAULT_MAX_KEYS,
) : RateLimiter {
    private val lock = ReentrantLock()
    private val entries =
        object : LinkedHashMap<String, ArrayDeque<Long>>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArrayDeque<Long>>?): Boolean =
                size > maxKeys
        }

    init {
        require(maxKeys > 0) { "maxKeys must be strictly positive." }
    }

    override fun evaluate(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision =
        lock.withLock {
            val nowMillis = clockProvider.now().toEpochMilli()
            val windowMillis = windowSeconds.coerceAtLeast(1L) * MILLIS_PER_SECOND
            val cutoff = nowMillis - windowMillis
            val key = "$bucket:$clientKey"
            val timestamps = entries.getOrPut(key) { ArrayDeque() }
            while (timestamps.isNotEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.removeFirst()
            }
            if (limit > 0L && timestamps.size < limit) {
                timestamps.addLast(nowMillis)
                RateLimitDecision(
                    allowed = true,
                    limit = limit,
                    remaining = (limit - timestamps.size).coerceAtLeast(0L),
                    retryAfterSeconds = 0L,
                )
            } else {
                val oldest = timestamps.peekFirst() ?: nowMillis
                val retryMillis = (oldest + windowMillis - nowMillis).coerceAtLeast(1L)
                val retrySeconds = ((retryMillis + MILLIS_PER_SECOND - 1L) / MILLIS_PER_SECOND).coerceAtLeast(1L)
                RateLimitDecision(
                    allowed = false,
                    limit = limit.coerceAtLeast(0L),
                    remaining = 0L,
                    retryAfterSeconds = retrySeconds,
                )
            }
        }

    companion object {
        const val DEFAULT_MAX_KEYS = 10_000
        private const val INITIAL_CAPACITY = 128
        private const val LOAD_FACTOR = 0.75f
        private const val MILLIS_PER_SECOND = 1000L
    }
}

/**
 * Atomic Redis Lua sliding-window rate limiter.
 * Uses a single server-side Lua script so ZREMRANGEBYSCORE + ZCARD + ZADD + PEXPIRE execute atomically.
 * Falls back to a bounded in-memory sliding-window limiter for the `auth` bucket when Redis is
 * unavailable or returns malformed output; non-auth buckets retain fail-open semantics.
 */
@Component
class RedisSlidingWindowRateLimiter(
    private val redisTemplate: StringRedisTemplate,
    private val rateLimitScript: DefaultRedisScript<List<*>>,
    private val clockProvider: ClockProvider,
) : RateLimiter {
    private val log = KotlinLogging.logger {}
    private val localFallback = BoundedInMemoryRateLimiter(clockProvider = clockProvider)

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
            parseDecision(bucket, clientKey, result, limit, windowSeconds)
        } catch (ex: DataAccessException) {
            handleFallback(bucket, clientKey, limit, windowSeconds, ex)
        }
    }

    override fun evaluateLocal(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision = localFallback.evaluate(bucket, clientKey, limit, windowSeconds)

    private fun parseDecision(
        bucket: String,
        clientKey: String,
        result: List<*>?,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision {
        if (result == null || result.size < EXPECTED_RESULT_SIZE) {
            return handleFallback(bucket, clientKey, limit, windowSeconds, cause = null)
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

    private fun handleFallback(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
        cause: Throwable?,
    ): RateLimitDecision =
        if (bucket == RateLimitingFilter.BUCKET_AUTH) {
            log.warn(cause) {
                "Rate limiter Redis unavailable or malformed for bucket=$bucket; using bounded local fallback."
            }
            localFallback.evaluate(bucket, clientKey, limit, windowSeconds)
        } else {
            log.warn(cause) { "Rate limiter Redis unavailable or malformed for bucket=$bucket; failing open." }
            RateLimitDecision(allowed = true, limit = limit, remaining = limit, retryAfterSeconds = 0)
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
 * authenticated non-public requests are keyed by verified principal UUID, public auth routes are
 * always keyed by source IP, and unauthenticated non-auth probes are isolated to local memory.
 */
@Component
class RateLimitingFilter(
    private val rateLimiter: RateLimiter,
    private val properties: RateLimitProperties,
    private val errorResponseWriter: ApiErrorResponseWriter,
    private val fintechMetrics: FintechMetrics,
) : OncePerRequestFilter() {
    private val log = KotlinLogging.logger {}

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
        val normalizedPath = normalizePath(request)
        val (bucket, limit) = resolveBucketAndLimit(normalizedPath)
        val clientKey = resolveClientKey(request, normalizedPath)
        val decision =
            if (clientKey.startsWith(IP_KEY_PREFIX) && bucket != BUCKET_AUTH) {
                rateLimiter.evaluateLocal(bucket, clientKey, limit, properties.windowSeconds)
            } else {
                rateLimiter.evaluate(bucket, clientKey, limit, properties.windowSeconds)
            }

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
        val rawPath = extractRawApplicationPath(request)
        val pathOnly = rawPath.substringBefore('?').substringBefore('#')
        val segments =
            pathOnly
                .split('/')
                .map { it.substringBefore(';') }
                .flatMap { segment -> decodeSegment(segment).split('/') }
                .map { it.substringBefore(';') }
                .filter { it.isNotEmpty() }
        return if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}"
    }

    private fun extractRawApplicationPath(request: HttpServletRequest): String {
        val parsed =
            try {
                ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value()
            } catch (ex: IllegalArgumentException) {
                log.debug(ex) { "Failed to parse request path with ServletRequestPathUtils; using raw URI fallback." }
                null
            }
        if (!parsed.isNullOrBlank()) {
            return parsed
        }
        val rawUri = request.requestURI.orEmpty()
        val contextPath = request.contextPath.orEmpty()
        return if (contextPath.isNotEmpty() && rawUri.startsWith(contextPath)) {
            rawUri.removePrefix(contextPath)
        } else {
            rawUri
        }
    }

    private fun decodeSegment(segment: String): String =
        try {
            UriUtils.decode(segment, StandardCharsets.UTF_8)
        } catch (ex: IllegalArgumentException) {
            log.debug(ex) { "Invalid percent-encoding in request path segment; keeping raw segment." }
            segment
        }

    private fun resolveBucketAndLimit(path: String): Pair<String, Long> =
        when {
            path == PREFIX_AUTH || path.startsWith("$PREFIX_AUTH/") -> BUCKET_AUTH to properties.authMaxRequests
            path == PREFIX_ORDERS || path.startsWith("$PREFIX_ORDERS/") -> BUCKET_ORDERS to properties.orderMaxRequests
            else -> BUCKET_DEFAULT to properties.defaultMaxRequests
        }

    private fun resolveClientKey(
        request: HttpServletRequest,
        normalizedPath: String,
    ): String {
        val remoteIp = request.remoteAddr?.takeIf { it.isNotBlank() } ?: "unknown"
        if (request.method.equals(METHOD_POST, ignoreCase = true) && normalizedPath in PUBLIC_AUTH_POST_PATHS) {
            return "$IP_KEY_PREFIX$remoteIp"
        }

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
        return if (principal != null) "user:$principal" else "$IP_KEY_PREFIX$remoteIp"
    }

    companion object {
        const val HEADER_LIMIT = "X-RateLimit-Limit"
        const val HEADER_REMAINING = "X-RateLimit-Remaining"
        const val HEADER_RETRY_AFTER = "Retry-After"
        const val BUCKET_AUTH = "auth"
        private const val BUCKET_ORDERS = "orders"
        private const val BUCKET_DEFAULT = "default"
        private const val PREFIX_AUTH = "/api/v1/auth"
        private const val PREFIX_ORDERS = "/api/v1/orders"
        private const val IP_KEY_PREFIX = "ip:"
        private const val METHOD_POST = "POST"

        private val PUBLIC_AUTH_POST_PATHS =
            setOf(
                "/api/v1/auth/register",
                "/api/v1/auth/login",
                "/api/v1/auth/refresh",
            )

        private val EXEMPT_PREFIXES =
            listOf(
                "/actuator/health",
                "/v3/api-docs",
                "/swagger-ui",
                "/swagger-ui.html",
            )
    }
}
