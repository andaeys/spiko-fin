package com.spiko.fin.auth.application.service

import com.spiko.fin.auth.domain.GeneratedRefreshToken
import com.spiko.fin.auth.domain.IssuedAccessToken
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.config.JwtProperties
import com.spiko.fin.shared.config.RsaKeyMaterial
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.UuidV7
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.stereotype.Service
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64

/**
 * Generates signed RS256 JWT access tokens and cryptographically random SHA-256-hashed refresh tokens.
 */
@Service
class JwtTokenProvider(
    private val jwtEncoder: JwtEncoder,
    private val keyMaterial: RsaKeyMaterial,
    private val jwtProperties: JwtProperties,
    private val clockProvider: ClockProvider,
) {
    private val secureRandom = SecureRandom()

    val refreshTokenTtl: Duration
        get() = jwtProperties.refreshTokenTtl

    fun generateAccessToken(user: User): IssuedAccessToken {
        val now = clockProvider.now()
        val expiresAt = now.plus(jwtProperties.accessTokenTtl)
        val tokenId = UuidV7.next().toString()

        val jwsHeader =
            JwsHeader
                .with(SignatureAlgorithm.RS256)
                .keyId(keyMaterial.keyId)
                .build()

        val claims =
            JwtClaimsSet
                .builder()
                .issuer(jwtProperties.issuer)
                .subject(user.id.toString())
                .id(tokenId)
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim(CLAIM_ROLES, listOf(user.role.name))
                .build()

        val encodedToken = jwtEncoder.encode(JwtEncoderParameters.from(jwsHeader, claims)).tokenValue
        return IssuedAccessToken(
            token = encodedToken,
            tokenId = tokenId,
            expiresAt = expiresAt,
            expiresInSeconds = jwtProperties.accessTokenTtl.seconds.coerceAtLeast(1L),
        )
    }

    fun generateRefreshToken(): GeneratedRefreshToken {
        val randomBytes = ByteArray(REFRESH_TOKEN_BYTE_LENGTH)
        secureRandom.nextBytes(randomBytes)
        val rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
        return GeneratedRefreshToken(
            rawToken = rawToken,
            tokenHash = hashRefreshToken(rawToken),
        )
    }

    fun hashRefreshToken(rawToken: String): String {
        val digest =
            MessageDigest
                .getInstance(SHA_256_ALGORITHM)
                .digest(rawToken.trim().toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    companion object {
        private const val CLAIM_ROLES = "roles"
        private const val REFRESH_TOKEN_BYTE_LENGTH = 32
        private const val SHA_256_ALGORITHM = "SHA-256"
    }
}
