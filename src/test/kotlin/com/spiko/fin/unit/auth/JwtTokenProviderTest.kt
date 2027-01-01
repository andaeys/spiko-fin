package com.spiko.fin.unit.auth

import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.shared.domain.UserId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

@DisplayName("JwtTokenProvider Unit Tests")
class JwtTokenProviderTest {
    private val fixedInstant = Instant.parse("2026-12-08T10:15:30Z")
    private val harness = AuthTestFixtures.createJwtHarness(instant = fixedInstant, issuer = "spiko-fin-unit")

    @Test
    fun `generateAccessToken produces RS256 JWT with kid, sub, jti, roles, iss, iat, and exp`() {
        val userId = UserId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"))
        val user = AuthTestFixtures.sampleUser(id = userId, role = Role.ADMIN, createdAt = fixedInstant)

        val issued = harness.tokenProvider.generateAccessToken(user)
        val decoded = harness.jwtDecoder.decode(issued.token)

        assertThat(issued.expiresInSeconds).isEqualTo(900L)
        assertThat(issued.expiresAt).isEqualTo(fixedInstant.plus(Duration.ofMinutes(15)))
        assertThat(decoded.headers["alg"]).isEqualTo("RS256")
        assertThat(decoded.headers["kid"]).isEqualTo(harness.keyMaterial.keyId)
        assertThat(decoded.subject).isEqualTo(userId.toString())
        assertThat(decoded.id).isEqualTo(issued.tokenId)
        assertThat(decoded.getClaimAsString("iss")).isEqualTo("spiko-fin-unit")
        assertThat(decoded.audience).containsExactly("spiko-fin-api")
        assertThat(decoded.issuedAt).isEqualTo(fixedInstant)
        assertThat(decoded.expiresAt).isEqualTo(fixedInstant.plus(Duration.ofMinutes(15)))
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ADMIN")
    }

    @Test
    fun `generateRefreshToken returns unique 256-bit opaque token and deterministic 64-char SHA-256 hex`() {
        val first = harness.tokenProvider.generateRefreshToken()
        val second = harness.tokenProvider.generateRefreshToken()

        assertThat(first.rawToken).isNotEqualTo(second.rawToken)
        assertThat(first.rawToken.length).isGreaterThanOrEqualTo(40)
        assertThat(first.tokenHash).hasSize(RefreshToken.SHA256_HEX_LENGTH)
        assertThat(first.tokenHash).matches("^[0-9a-f]{64}$")
        assertThat(harness.tokenProvider.hashRefreshToken("  ${first.rawToken}  ")).isEqualTo(first.tokenHash)
        assertThat(harness.tokenProvider.refreshTokenTtl).isEqualTo(Duration.ofDays(7))
    }
}
