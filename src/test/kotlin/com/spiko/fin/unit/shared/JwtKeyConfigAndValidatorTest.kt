package com.spiko.fin.unit.shared

import com.spiko.fin.shared.config.JwtDenylistValidator
import com.spiko.fin.shared.config.JwtKeyConfig
import com.spiko.fin.shared.config.JwtProperties
import com.spiko.fin.shared.config.TokenDenylistLookup
import com.spiko.fin.shared.domain.Sha256
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.web.AuthenticatedUser
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jwt.Jwt
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

@DisplayName("JwtKeyConfig, JwtDenylistValidator & AuthenticatedUser Unit Tests")
class JwtKeyConfigAndValidatorTest {
    private val keyConfig = JwtKeyConfig()

    @Test
    fun `buildRsaKeyMaterial parses PEM keys with escaped newlines and computes deterministic kid`() {
        val pair = generateRsaKeyPair()
        val publicPem = wrapPem("PUBLIC KEY", pair.public.encoded, newline = "\\n")
        val privatePem = wrapPem("PRIVATE KEY", pair.private.encoded, newline = "\n")

        val material =
            keyConfig.buildRsaKeyMaterial(
                JwtProperties(
                    publicKeyPem = publicPem,
                    privateKeyPem = privatePem,
                    allowEphemeralKeyGeneration = false,
                ),
            )

        assertThat(material.publicKey).isEqualTo(pair.public)
        assertThat(material.privateKey).isEqualTo(pair.private)
        assertThat(material.keyId).hasSize(16).matches("^[0-9a-f]{16}$")
        assertThat(material.toString()).doesNotContain("privateKey")
    }

    @Test
    fun `buildRsaKeyMaterial fails fast when keys are missing, partial, mismatched, or weak`() {
        assertThatThrownBy {
            keyConfig.buildRsaKeyMaterial(JwtProperties(allowEphemeralKeyGeneration = false))
        }.isInstanceOf(IllegalStateException::class.java)

        assertThatThrownBy {
            keyConfig.buildRsaKeyMaterial(JwtProperties(publicKeyPem = "abc", allowEphemeralKeyGeneration = true))
        }.isInstanceOf(IllegalStateException::class.java)

        val pairA = generateRsaKeyPair()
        val pairB = generateRsaKeyPair()
        assertThatThrownBy {
            keyConfig.buildRsaKeyMaterial(
                JwtProperties(
                    publicKeyPem = wrapPem("PUBLIC KEY", pairA.public.encoded, "\n"),
                    privateKeyPem = wrapPem("PRIVATE KEY", pairB.private.encoded, "\n"),
                ),
            )
        }.isInstanceOf(IllegalStateException::class.java)

        val weakPair = generateRsaKeyPair(bits = 1024)
        assertThatThrownBy {
            keyConfig.buildRsaKeyMaterial(
                JwtProperties(
                    publicKeyPem = wrapPem("PUBLIC KEY", weakPair.public.encoded, "\n"),
                    privateKeyPem = wrapPem("PRIVATE KEY", weakPair.private.encoded, "\n"),
                ),
            )
        }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `JwtDenylistValidator rejects missing jti and denylisted jti`() {
        val validator = JwtDenylistValidator(TokenDenylistLookup { it == "revoked-jti" })
        val now = Instant.parse("2026-12-08T10:00:00Z")

        val validJwt =
            Jwt
                .withTokenValue("tok-1")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .jti("active-jti")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build()
        val revokedJwt =
            Jwt
                .withTokenValue("tok-2")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .jti("revoked-jti")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build()
        val missingJtiJwt =
            Jwt
                .withTokenValue("tok-3")
                .header("alg", "RS256")
                .subject(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build()

        assertThat(validator.validate(validJwt).hasErrors()).isFalse()
        assertThat(validator.validate(revokedJwt).hasErrors()).isTrue()
        assertThat(validator.validate(missingJtiJwt).hasErrors()).isTrue()
    }

    @Test
    fun `AuthenticatedUser extracts UUID subject, roles, jti, and exp or rejects invalid sub`() {
        val userId = UUID.randomUUID()
        val exp = Instant.parse("2026-12-08T12:00:00Z")
        val jwt =
            Jwt
                .withTokenValue("tok")
                .header("alg", "RS256")
                .subject(userId.toString())
                .jti("jti-123")
                .claim("roles", listOf("INVESTOR", "ADMIN"))
                .expiresAt(exp)
                .build()

        val principal = AuthenticatedUser.fromJwt(jwt)
        assertThat(principal.userId).isEqualTo(UserId(userId))
        assertThat(principal.roles).containsExactlyInAnyOrder("INVESTOR", "ADMIN")
        assertThat(principal.tokenId).isEqualTo("jti-123")
        assertThat(principal.tokenExpiresAt).isEqualTo(exp)

        val badJwt =
            Jwt
                .withTokenValue("tok-bad")
                .header("alg", "RS256")
                .subject("not-a-uuid")
                .build()
        assertThatThrownBy { AuthenticatedUser.fromJwt(badJwt) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `JwtProperties fails fast on blank issuer or non-positive TTLs`() {
        assertThatThrownBy { JwtProperties(issuer = "   ") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(accessTokenTtl = Duration.ZERO) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(refreshTokenTtl = Duration.ofSeconds(-1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `Sha256 produces deterministic hex digests and validates positive prefix length`() {
        val expectedEmptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertThat(Sha256.hex("")).isEqualTo(expectedEmptyHash)
        assertThat(Sha256.hexPrefix(ByteArray(0), 8)).isEqualTo(expectedEmptyHash.take(16))
        assertThatThrownBy { Sha256.hexPrefix(ByteArray(0), 0) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    private fun generateRsaKeyPair(bits: Int = 2048): KeyPair =
        KeyPairGenerator
            .getInstance("RSA")
            .apply { initialize(bits) }
            .generateKeyPair()

    private fun wrapPem(
        label: String,
        der: ByteArray,
        newline: String,
    ): String {
        val boundaryPrefix = "-----"
        val header = "${boundaryPrefix}BEGIN $label$boundaryPrefix"
        val footer = "${boundaryPrefix}END $label$boundaryPrefix"
        val encoded = Base64.getEncoder().encodeToString(der)
        return "$header$newline$encoded$newline$footer"
    }
}
