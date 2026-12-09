package com.spiko.fin.shared.config

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.proc.SecurityContext
import com.spiko.fin.shared.domain.ClockProvider
import io.github.oshai.kotlinlogging.KotlinLogging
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
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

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

        val timestampValidator = JwtTimestampValidator().apply { setClock(clockProvider.clock()) }
        val issuerValidator = JwtIssuerValidator(jwtProperties.issuer)
        val denylistValidator = JwtDenylistValidator(tokenDenylistLookup)
        decoder.setJwtValidator(
            DelegatingOAuth2TokenValidator(
                timestampValidator,
                issuerValidator,
                denylistValidator,
            ),
        )
        return decoder
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()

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

    private fun computeKeyId(publicKey: RSAPublicKey): String {
        val digest = MessageDigest.getInstance(SHA_256_ALGORITHM).digest(publicKey.encoded)
        return digest
            .take(KEY_ID_BYTE_COUNT)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    companion object {
        private const val RSA_ALGORITHM = "RSA"
        private const val SHA_256_ALGORITHM = "SHA-256"
        private const val MIN_RSA_KEY_BITS = 2048
        private const val KEY_ID_BYTE_COUNT = 8
        private val PEM_BOUNDARY_REGEX = Regex("-----+(?:BEGIN|END)[^-]+-----+")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
