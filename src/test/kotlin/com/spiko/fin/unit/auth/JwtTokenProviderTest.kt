package com.spiko.fin.unit.auth

import com.spiko.fin.auth.application.service.JwtTokenProvider
import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.config.JwtKeyConfig
import com.spiko.fin.shared.config.JwtProperties
import com.spiko.fin.shared.config.TokenDenylistLookup
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.UserId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@DisplayName("JwtTokenProvider Unit Tests")
class JwtTokenProviderTest {
    private val fixedInstant = Instant.parse("2026-12-08T10:15:30Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val jwtProperties =
        JwtProperties(
            issuer = "spiko-fin-unit",
            accessTokenTtl = Duration.ofMinutes(15),
            refreshTokenTtl = Duration.ofDays(7),
            allowEphemeralKeyGeneration = true,
        )
    private val keyConfig = JwtKeyConfig()
    private val keyMaterial = keyConfig.buildRsaKeyMaterial(jwtProperties)
    private val jwtEncoder = keyConfig.jwtEncoder(keyMaterial)
    private val jwtDecoder =
        keyConfig.jwtDecoder(
            keyMaterial = keyMaterial,
            jwtProperties = jwtProperties,
            clockProvider = clockProvider,
            tokenDenylistLookup = TokenDenylistLookup { false },
        )
    private val provider =
        JwtTokenProvider(
            jwtEncoder = jwtEncoder,
            keyMaterial = keyMaterial,
            jwtProperties = jwtProperties,
            clockProvider = clockProvider,
        )

    @Test
    fun `generateAccessToken produces RS256 JWT with kid, sub, jti, roles, iss, iat, and exp`() {
        val userId = UserId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"))
        val user =
            User(
                id = userId,
                email = "investor@spiko.fin",
                passwordHash = "hash",
                fullName = "Ada Lovelace",
                role = Role.ADMIN,
                status = UserStatus.ACTIVE,
                createdAt = fixedInstant,
            )

        val issued = provider.generateAccessToken(user)
        val decoded = jwtDecoder.decode(issued.token)

        assertThat(issued.expiresInSeconds).isEqualTo(900L)
        assertThat(issued.expiresAt).isEqualTo(fixedInstant.plus(Duration.ofMinutes(15)))
        assertThat(decoded.headers["alg"]).isEqualTo("RS256")
        assertThat(decoded.headers["kid"]).isEqualTo(keyMaterial.keyId)
        assertThat(decoded.subject).isEqualTo(userId.toString())
        assertThat(decoded.id).isEqualTo(issued.tokenId)
        assertThat(decoded.getClaimAsString("iss")).isEqualTo("spiko-fin-unit")
        assertThat(decoded.issuedAt).isEqualTo(fixedInstant)
        assertThat(decoded.expiresAt).isEqualTo(fixedInstant.plus(Duration.ofMinutes(15)))
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ADMIN")
    }

    @Test
    fun `generateRefreshToken returns unique 256-bit opaque token and deterministic 64-char SHA-256 hex`() {
        val first = provider.generateRefreshToken()
        val second = provider.generateRefreshToken()

        assertThat(first.rawToken).isNotEqualTo(second.rawToken)
        assertThat(first.rawToken.length).isGreaterThanOrEqualTo(40)
        assertThat(first.tokenHash).hasSize(RefreshToken.SHA256_HEX_LENGTH)
        assertThat(first.tokenHash).matches("^[0-9a-f]{64}$")
        assertThat(provider.hashRefreshToken("  ${first.rawToken}  ")).isEqualTo(first.tokenHash)
        assertThat(provider.refreshTokenTtl).isEqualTo(Duration.ofDays(7))
    }
}
