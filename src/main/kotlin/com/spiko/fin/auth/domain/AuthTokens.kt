package com.spiko.fin.auth.domain

import java.time.Instant

/**
 * Signed RS256 JWT access token metadata.
 */
data class IssuedAccessToken(
    val token: String,
    val tokenId: String,
    val expiresAt: Instant,
    val expiresInSeconds: Long,
) {
    override fun toString(): String =
        "IssuedAccessToken(token='[REDACTED]', tokenId='$tokenId', " +
            "expiresAt=$expiresAt, expiresInSeconds=$expiresInSeconds)"
}

/**
 * Newly generated opaque refresh token along with its SHA-256 storage digest.
 */
data class GeneratedRefreshToken(
    val rawToken: String,
    val tokenHash: String,
) {
    override fun toString(): String = "GeneratedRefreshToken(rawToken='[REDACTED]', tokenHash='[REDACTED]')"
}

/**
 * Combined access + refresh token pair returned on registration, login, and refresh rotation.
 */
data class AuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String = BEARER_TOKEN_TYPE,
    val expiresInSeconds: Long,
) {
    override fun toString(): String =
        "AuthTokens(accessToken='[REDACTED]', refreshToken='[REDACTED]', " +
            "tokenType='$tokenType', expiresInSeconds=$expiresInSeconds)"

    companion object {
        const val BEARER_TOKEN_TYPE = "Bearer"
    }
}
