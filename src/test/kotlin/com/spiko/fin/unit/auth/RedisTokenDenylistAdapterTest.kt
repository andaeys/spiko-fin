package com.spiko.fin.unit.auth

import com.spiko.fin.auth.adapter.out.redis.RedisTokenDenylistAdapter
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

@DisplayName("RedisTokenDenylistAdapter Unit Tests")
class RedisTokenDenylistAdapterTest {
    private val redisTemplate = mockk<StringRedisTemplate>()
    private val valueOps = mockk<ValueOperations<String, String>>()
    private val adapter = RedisTokenDenylistAdapter(redisTemplate)

    @Test
    fun `denylist stores marker with TTL when positive and skips zero or negative TTL`() {
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.set("spiko:auth:denylist:jti-1", "1", Duration.ofMinutes(5)) } just Runs

        adapter.denylist("jti-1", Duration.ofMinutes(5))
        adapter.denylist("jti-zero", Duration.ZERO)
        adapter.denylist("jti-neg", Duration.ofSeconds(-1))

        verify(exactly = 1) { valueOps.set("spiko:auth:denylist:jti-1", "1", Duration.ofMinutes(5)) }
        verify(exactly = 0) { valueOps.set("spiko:auth:denylist:jti-zero", any(), any<Duration>()) }
        verify(exactly = 0) { valueOps.set("spiko:auth:denylist:jti-neg", any(), any<Duration>()) }
    }

    @Test
    fun `isDenylisted returns key presence and fails closed when Redis throws DataAccessException`() {
        every { redisTemplate.hasKey("spiko:auth:denylist:jti-revoked") } returns true
        every { redisTemplate.hasKey("spiko:auth:denylist:jti-active") } returns false
        every { redisTemplate.hasKey("spiko:auth:denylist:jti-down") } throws QueryTimeoutException("Redis down")

        assertThat(adapter.isDenylisted("jti-revoked")).isTrue()
        assertThat(adapter.isDenylisted("jti-active")).isFalse()
        assertThat(adapter.isDenylisted("jti-down")).isTrue()
    }
}
