package com.spiko.fin.shared.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Externalized RS256 JWT and refresh token configuration properties.
 */
@ConfigurationProperties(prefix = "spiko.security.jwt")
data class JwtProperties(
    val issuer: String = DEFAULT_ISSUER,
    val audience: String = DEFAULT_AUDIENCE,
    val clockSkewSeconds: Long = DEFAULT_CLOCK_SKEW_SECONDS,
    val accessTokenTtl: Duration = Duration.ofMinutes(DEFAULT_ACCESS_TTL_MINUTES),
    val refreshTokenTtl: Duration = Duration.ofDays(DEFAULT_REFRESH_TTL_DAYS),
    val publicKeyPem: String = "",
    val privateKeyPem: String = "",
    val allowEphemeralKeyGeneration: Boolean = false,
) {
    init {
        require(issuer.isNotBlank()) { "spiko.security.jwt.issuer must not be blank." }
        require(audience.isNotBlank()) { "spiko.security.jwt.audience must not be blank." }
        require(clockSkewSeconds >= 0L) { "spiko.security.jwt.clock-skew-seconds must be non-negative." }
        require(!accessTokenTtl.isNegative && !accessTokenTtl.isZero) {
            "spiko.security.jwt.access-token-ttl must be strictly positive."
        }
        require(!refreshTokenTtl.isNegative && !refreshTokenTtl.isZero) {
            "spiko.security.jwt.refresh-token-ttl must be strictly positive."
        }
    }

    override fun toString(): String =
        "JwtProperties(issuer='$issuer', audience='$audience', clockSkewSeconds=$clockSkewSeconds, " +
            "accessTokenTtl=$accessTokenTtl, refreshTokenTtl=$refreshTokenTtl, " +
            "publicKeyConfigured=${publicKeyPem.isNotBlank()}, " +
            "privateKeyPem='[REDACTED]', allowEphemeralKeyGeneration=$allowEphemeralKeyGeneration)"

    companion object {
        const val DEFAULT_ISSUER = "spiko-fin"
        const val DEFAULT_AUDIENCE = "spiko-fin-api"
        const val DEFAULT_CLOCK_SKEW_SECONDS = 30L
        private const val DEFAULT_ACCESS_TTL_MINUTES = 15L
        private const val DEFAULT_REFRESH_TTL_DAYS = 7L
    }
}
