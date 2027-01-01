package com.spiko.fin.unit.shared

import com.spiko.fin.shared.config.BoundedPasswordEncoder
import com.spiko.fin.shared.config.JwtDenylistValidator
import com.spiko.fin.shared.config.JwtKeyConfig
import com.spiko.fin.shared.config.JwtProperties
import com.spiko.fin.shared.config.TokenDenylistLookup
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ServiceUnavailableException
import com.spiko.fin.shared.domain.Sha256
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.web.AuthenticatedUser
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtValidationException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    fun `JwtProperties fails fast on blank issuer, blank audience, negative skew, or non-positive TTLs`() {
        assertThatThrownBy { JwtProperties(issuer = "   ") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(audience = "   ") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(clockSkewSeconds = -1L) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(accessTokenTtl = Duration.ZERO) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { JwtProperties(refreshTokenTtl = Duration.ofSeconds(-1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `jwtDecoder rejects missing or wrong audience and enforces configured clock skew and denylist`() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val properties =
            JwtProperties(
                issuer = "spiko-fin-test",
                audience = "spiko-fin-api",
                clockSkewSeconds = 30L,
                allowEphemeralKeyGeneration = true,
            )
        val keyMaterial = keyConfig.buildRsaKeyMaterial(properties)
        val encoder = keyConfig.jwtEncoder(keyMaterial)
        val decoder =
            keyConfig.jwtDecoder(
                keyMaterial = keyMaterial,
                jwtProperties = properties,
                clockProvider = fixedClock(now),
                tokenDenylistLookup = TokenDenylistLookup { it == "jti-revoked-skew" },
            )
        val sign = { id: String, aud: List<String>?, exp: Instant ->
            signTestJwt(encoder, keyMaterial.keyId, id, aud, now.minusSeconds(120) to exp)
        }

        assertThatThrownBy { decoder.decode(sign("jti-no-aud", null, now.plusSeconds(60))) }
            .isInstanceOf(JwtValidationException::class.java)
        assertThatThrownBy { decoder.decode(sign("jti-wrong-aud", listOf("other"), now.plusSeconds(60))) }
            .isInstanceOf(JwtValidationException::class.java)
        assertThat(decoder.decode(sign("jti-valid-skew", listOf("spiko-fin-api"), now.minusSeconds(5))).id)
            .isEqualTo("jti-valid-skew")
        assertThatThrownBy { decoder.decode(sign("jti-revoked-skew", listOf("spiko-fin-api"), now.minusSeconds(5))) }
            .isInstanceOf(JwtValidationException::class.java)
        assertThatThrownBy { decoder.decode(sign("jti-expired", listOf("spiko-fin-api"), now.minusSeconds(31))) }
            .isInstanceOf(JwtValidationException::class.java)
    }

    private fun signTestJwt(
        encoder: org.springframework.security.oauth2.jwt.JwtEncoder,
        keyId: String,
        id: String,
        audience: List<String>?,
        validity: Pair<Instant, Instant>,
    ): String {
        val header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build()
        val builder =
            JwtClaimsSet
                .builder()
                .issuer("spiko-fin-test")
                .subject(UUID.randomUUID().toString())
                .id(id)
                .issuedAt(validity.first)
                .expiresAt(validity.second)
        if (audience != null) {
            builder.audience(audience)
        }
        return encoder.encode(JwtEncoderParameters.from(header, builder.build())).tokenValue
    }

    private fun fixedClock(instant: Instant): ClockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(instant, ZoneOffset.UTC)
        }

    @Test
    fun `BoundedPasswordEncoder rejects with ServiceUnavailableException when semaphore permits are exhausted`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockingDelegate =
            object : PasswordEncoder {
                override fun encode(rawPassword: CharSequence?): String {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return "hash"
                }

                override fun matches(
                    rawPassword: CharSequence?,
                    encodedPassword: String?,
                ): Boolean {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return true
                }
            }
        val encoder = BoundedPasswordEncoder(delegate = blockingDelegate, maxConcurrency = 1, acquireTimeoutMs = 50L)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val holder = executor.submit<String?> { encoder.encode("pw") }
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

            assertThatThrownBy { encoder.matches("pw", "hash") }
                .isInstanceOf(ServiceUnavailableException::class.java)
                .satisfies({ ex ->
                    assertThat((ex as ServiceUnavailableException).errorCode.httpStatus).isEqualTo(503)
                })

            release.countDown()
            assertThat(holder.get(5, TimeUnit.SECONDS)).isEqualTo("hash")
            assertThat(encoder.matches("pw", "hash")).isTrue()
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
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
