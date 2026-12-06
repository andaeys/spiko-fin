package com.spiko.fin.shared.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Externalized configuration for Redis sliding-window HTTP rate limiting.
 */
@ConfigurationProperties(prefix = "spiko.rate-limit")
data class RateLimitProperties(
    val enabled: Boolean = true,
    val windowSeconds: Long = 60L,
    val defaultMaxRequests: Long = 120L,
    val authMaxRequests: Long = 20L,
    val orderMaxRequests: Long = 60L,
)
