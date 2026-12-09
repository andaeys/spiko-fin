package com.spiko.fin.shared.domain

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Centralized deterministic SHA-256 hex hashing utility used across idempotency request hashing,
 * refresh token storage digests, and RSA public-key fingerprints.
 */
object Sha256 {
    private const val ALGORITHM = "SHA-256"

    fun hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance(ALGORITHM)
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }

    fun hex(input: String): String = hex(input.toByteArray(StandardCharsets.UTF_8))

    fun hexPrefix(
        bytes: ByteArray,
        byteCount: Int,
    ): String {
        require(byteCount > 0) { "byteCount must be positive." }
        return MessageDigest
            .getInstance(ALGORITHM)
            .digest(bytes)
            .take(byteCount)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
