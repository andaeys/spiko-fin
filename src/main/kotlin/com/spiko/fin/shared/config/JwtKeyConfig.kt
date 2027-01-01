package com.spiko.fin.shared.config

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.proc.SecurityContext
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ServiceUnavailableException
import com.spiko.fin.shared.domain.Sha256
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Holds the active RS256 asymmetric keypair and deterministic public-key fingerprint (`keyId`).
 */
data class RsaKeyMaterial(
    val publicKey: RSAPublicKey,
    val privateKey: RSAPrivateKey,
    val keyId: String,
) {
    override fun toString(): String = "RsaKeyMaterial(keyId='$keyId', algorithm='${publicKey.algorithm}')"
}

/**
 * Validates that every RS256 access token carries a non-blank `jti` and has not been revoked
 * in the Redis logout denylist.
 */
class JwtDenylistValidator(
    private val denylistLookup: TokenDenylistLookup,
) : OAuth2TokenValidator<Jwt> {
    override fun validate(token: Jwt): OAuth2TokenValidatorResult {
        val tokenId = token.id
        return when {
            tokenId.isNullOrBlank() ->
                OAuth2TokenValidatorResult.failure(
                    OAuth2Error(ERROR_CODE_INVALID_TOKEN, "Missing token identifier.", null),
                )
            denylistLookup.isDenylisted(tokenId) ->
                OAuth2TokenValidatorResult.failure(
                    OAuth2Error(ERROR_CODE_INVALID_TOKEN, "Token has been revoked.", null),
                )
            else -> OAuth2TokenValidatorResult.success()
        }
    }

    companion object {
        private const val ERROR_CODE_INVALID_TOKEN = "invalid_token"
    }
}

/**
 * Concurrency bulkhead around Argon2id hashing/verification backed by a fair [Semaphore]
 * to prevent CPU and memory exhaustion during login/registration bursts.
 */
class BoundedPasswordEncoder(
    private val delegate: PasswordEncoder,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val acquireTimeoutMs: Long = DEFAULT_ACQUIRE_TIMEOUT_MS,
) : PasswordEncoder {
    private val semaphore = Semaphore(maxConcurrency, true)

    init {
        require(maxConcurrency > 0) { "spiko.security.argon2.max-concurrency must be strictly positive." }
        require(acquireTimeoutMs >= 0L) { "spiko.security.argon2.acquire-timeout-ms must be non-negative." }
    }

    override fun encode(rawPassword: CharSequence?): String? = withPermit { delegate.encode(rawPassword) }

    override fun matches(
        rawPassword: CharSequence?,
        encodedPassword: String?,
    ): Boolean = withPermit { delegate.matches(rawPassword, encodedPassword) }

    override fun upgradeEncoding(encodedPassword: String?): Boolean = delegate.upgradeEncoding(encodedPassword)

    private inline fun <T> withPermit(action: () -> T): T {
        val acquired =
            try {
                semaphore.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ServiceUnavailableException(
                    message = "Authentication service interrupted. Please retry shortly.",
                    cause = ex,
                )
            }
        if (!acquired) {
            throw ServiceUnavailableException(
                message = "Authentication service is temporarily overloaded. Please retry shortly.",
            )
        }
        return try {
            action()
        } finally {
            semaphore.release()
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 8
        const val DEFAULT_ACQUIRE_TIMEOUT_MS = 2000L
    }
}

/**
 * Configures RS256 JWT signing/verification keys, Argon2id password hashing, and token denylist validation.
 */
@Configuration
@EnableConfigurationProperties(JwtProperties::class)
class JwtKeyConfig {
    private val log = KotlinLogging.logger {}

    @Bean
    fun rsaKeyMaterial(jwtProperties: JwtProperties): RsaKeyMaterial = buildRsaKeyMaterial(jwtProperties)

    @Bean
    fun jwtEncoder(keyMaterial: RsaKeyMaterial): JwtEncoder {
        val rsaJwk =
            RSAKey
                .Builder(keyMaterial.publicKey)
                .privateKey(keyMaterial.privateKey)
                .keyID(keyMaterial.keyId)
                .build()
        return NimbusJwtEncoder(ImmutableJWKSet<SecurityContext>(JWKSet(rsaJwk)))
    }

    @Bean
    fun jwtDecoder(
        keyMaterial: RsaKeyMaterial,
        jwtProperties: JwtProperties,
        clockProvider: ClockProvider,
        tokenDenylistLookup: TokenDenylistLookup,
    ): JwtDecoder {
        val decoder =
            NimbusJwtDecoder
                .withPublicKey(keyMaterial.publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build()

        val timestampValidator =
            JwtTimestampValidator(Duration.ofSeconds(jwtProperties.clockSkewSeconds)).apply {
                setClock(clockProvider.clock())
            }
        val issuerValidator = JwtIssuerValidator(jwtProperties.issuer)
        val audienceValidator =
            JwtClaimValidator<List<String>>(AUDIENCE_CLAIM) { aud ->
                aud != null && jwtProperties.audience in aud
            }
        val denylistValidator = JwtDenylistValidator(tokenDenylistLookup)
        decoder.setJwtValidator(
            DelegatingOAuth2TokenValidator(
                timestampValidator,
                issuerValidator,
                audienceValidator,
                denylistValidator,
            ),
        )
        return decoder
    }

    @Bean
    fun passwordEncoder(
        @Value("\${spiko.security.argon2.max-concurrency:${BoundedPasswordEncoder.DEFAULT_MAX_CONCURRENCY}}")
        maxConcurrency: Int = BoundedPasswordEncoder.DEFAULT_MAX_CONCURRENCY,
        @Value("\${spiko.security.argon2.acquire-timeout-ms:${BoundedPasswordEncoder.DEFAULT_ACQUIRE_TIMEOUT_MS}}")
        acquireTimeoutMs: Long = BoundedPasswordEncoder.DEFAULT_ACQUIRE_TIMEOUT_MS,
    ): PasswordEncoder =
        BoundedPasswordEncoder(
            delegate = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
            maxConcurrency = maxConcurrency,
            acquireTimeoutMs = acquireTimeoutMs,
        )

    fun buildRsaKeyMaterial(jwtProperties: JwtProperties): RsaKeyMaterial {
        val hasPublic = jwtProperties.publicKeyPem.isNotBlank()
        val hasPrivate = jwtProperties.privateKeyPem.isNotBlank()

        check(!(hasPublic xor hasPrivate)) {
            "Both spiko.security.jwt.public-key-pem and private-key-pem must be configured together."
        }

        val (publicKey, privateKey) =
            if (hasPublic && hasPrivate) {
                parsePemPair(jwtProperties.publicKeyPem, jwtProperties.privateKeyPem)
            } else if (jwtProperties.allowEphemeralKeyGeneration) {
                log.warn {
                    "Generating ephemeral RS256 keypair in memory for non-production use. " +
                        "Tokens will not survive process restarts."
                }
                generateEphemeralKeyPair()
            } else {
                error("RS256 RSA keypair must be configured when ephemeral key generation is disabled.")
            }

        val keyId = computeKeyId(publicKey)
        return RsaKeyMaterial(publicKey = publicKey, privateKey = privateKey, keyId = keyId)
    }

    private fun parsePemPair(
        publicKeyPem: String,
        privateKeyPem: String,
    ): Pair<RSAPublicKey, RSAPrivateKey> {
        val keyFactory = KeyFactory.getInstance(RSA_ALGORITHM)
        val publicBytes = decodePem(publicKeyPem)
        val privateBytes = decodePem(privateKeyPem)

        val publicKey =
            keyFactory.generatePublic(X509EncodedKeySpec(publicBytes)) as? RSAPublicKey
                ?: error("Configured public key is not an RSA X.509 key.")
        val privateKey =
            keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateBytes)) as? RSAPrivateKey
                ?: error("Configured private key is not an RSA PKCS#8 key.")

        check(publicKey.modulus.bitLength() >= MIN_RSA_KEY_BITS) {
            "RSA public key size must be at least $MIN_RSA_KEY_BITS bits."
        }
        check(privateKey.modulus == publicKey.modulus) {
            "Configured RSA public and private keys do not belong to the same keypair."
        }
        return publicKey to privateKey
    }

    private fun decodePem(rawPem: String): ByteArray {
        val normalized =
            rawPem
                .replace("\\n", "\n")
                .replace(PEM_BOUNDARY_REGEX, "")
                .replace(WHITESPACE_REGEX, "")
        return Base64.getDecoder().decode(normalized)
    }

    private fun generateEphemeralKeyPair(): Pair<RSAPublicKey, RSAPrivateKey> {
        val generator = KeyPairGenerator.getInstance(RSA_ALGORITHM)
        generator.initialize(MIN_RSA_KEY_BITS)
        val pair = generator.generateKeyPair()
        return (pair.public as RSAPublicKey) to (pair.private as RSAPrivateKey)
    }

    private fun computeKeyId(publicKey: RSAPublicKey): String = Sha256.hexPrefix(publicKey.encoded, KEY_ID_BYTE_COUNT)

    companion object {
        private const val RSA_ALGORITHM = "RSA"
        private const val AUDIENCE_CLAIM = "aud"
        private const val MIN_RSA_KEY_BITS = 2048
        private const val KEY_ID_BYTE_COUNT = 8
        private val PEM_BOUNDARY_REGEX = Regex("-----+(?:BEGIN|END)[^-]+-----+")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
