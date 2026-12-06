package com.spiko.fin.shared.config

import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.EnableCaching
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.cache.RedisCacheConfiguration
import org.springframework.data.redis.cache.RedisCacheManager
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializationContext
import org.springframework.data.redis.serializer.StringRedisSerializer
import tools.jackson.databind.ObjectMapper
import java.time.Duration

/**
 * Redis configuration providing:
 * 1. Atomic Lua sliding-window rate-limiting script.
 * 2. Short-TTL RedisCacheManager for product catalog and NAV price reads.
 */
@Configuration
@EnableCaching
class RedisConfig {
    @Bean
    fun rateLimitScript(): DefaultRedisScript<List<*>> =
        DefaultRedisScript<List<*>>().apply {
            setScriptText(SLIDING_WINDOW_LUA_SCRIPT)
            resultType = List::class.java
        }

    @Bean
    fun cacheManager(
        connectionFactory: RedisConnectionFactory,
        objectMapper: ObjectMapper,
    ): CacheManager {
        val valueSerializer = GenericJacksonJsonRedisSerializer(objectMapper)
        val defaultConfig =
            RedisCacheConfiguration
                .defaultCacheConfig()
                .prefixCacheNameWith(CACHE_PREFIX)
                .entryTtl(Duration.ofSeconds(DEFAULT_CACHE_TTL_SECONDS))
                .disableCachingNullValues()
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(valueSerializer))

        val cacheConfigs =
            mapOf(
                CACHE_PRODUCT_CATALOG to defaultConfig.entryTtl(Duration.ofSeconds(PRODUCT_CACHE_TTL_SECONDS)),
                CACHE_PRODUCT_PRICES to defaultConfig.entryTtl(Duration.ofSeconds(PRICE_CACHE_TTL_SECONDS)),
            )

        return RedisCacheManager
            .builder(connectionFactory)
            .cacheDefaults(defaultConfig)
            .withInitialCacheConfigurations(cacheConfigs)
            .build()
    }

    companion object {
        const val CACHE_PRODUCT_CATALOG = "product-catalog"
        const val CACHE_PRODUCT_PRICES = "product-prices"
        private const val CACHE_PREFIX = "spiko:cache:"
        private const val DEFAULT_CACHE_TTL_SECONDS = 60L
        private const val PRODUCT_CACHE_TTL_SECONDS = 60L
        private const val PRICE_CACHE_TTL_SECONDS = 30L

        private val SLIDING_WINDOW_LUA_SCRIPT =
            """
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local window = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]

            redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
            local count = redis.call('ZCARD', key)
            if count >= limit then
              local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
              local retryMs = window
              if oldest[2] then
                retryMs = math.max(1000, window - (now - tonumber(oldest[2])))
              end
              return {0, 0, math.ceil(retryMs / 1000)}
            end

            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, window)
            return {1, limit - count - 1, 0}
            """.trimIndent()
    }
}
