package com.spiko.fin.auth.adapter.out.redis

import com.spiko.fin.auth.application.port.out.TokenDenylistPort
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Redis-backed JTI denylist providing instant access-token revocation on logout.
 * Callers include the JWT clock-skew buffer in `ttl` so tokens logged out near or slightly past
 * `exp` remain revoked for the entire verifier acceptance window.
 * Fails closed if Redis is unreachable so revoked tokens cannot bypass verification.
 */
@Component
class RedisTokenDenylistAdapter(
    private val redisTemplate: StringRedisTemplate,
) : TokenDenylistPort {
    private val log = KotlinLogging.logger {}

    override fun denylist(
        tokenId: String,
        ttl: Duration,
    ) {
        if (ttl.isNegative || ttl.isZero) {
            return
        }
        redisTemplate.opsForValue().set(denylistKey(tokenId), DENYLIST_VALUE, ttl)
    }

    override fun isDenylisted(tokenId: String): Boolean =
        try {
            redisTemplate.hasKey(denylistKey(tokenId)) == true
        } catch (ex: DataAccessException) {
            log.error(ex) { "Redis token denylist lookup failed for jti=$tokenId; failing closed." }
            true
        }

    private fun denylistKey(tokenId: String): String = "$KEY_PREFIX$tokenId"

    companion object {
        private const val KEY_PREFIX = "spiko:auth:denylist:"
        private const val DENYLIST_VALUE = "1"
    }
}
