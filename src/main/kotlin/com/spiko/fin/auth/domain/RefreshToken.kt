package com.spiko.fin.auth.domain

import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.UuidV7
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Rotating opaque refresh token record tracked per token family for replay/theft detection.
 */
data class RefreshToken(
    val id: UUID,
    val userId: UserId,
    val tokenFamilyId: UUID,
    val tokenHash: String,
    val revoked: Boolean,
    val expiresAt: Instant,
    val createdAt: Instant,
) {
    fun isExpired(now: Instant): Boolean = !expiresAt.isAfter(now)

    fun revoke(): RefreshToken = copy(revoked = true)

    override fun toString(): String =
        "RefreshToken(id=$id, userId=$userId, tokenFamilyId=$tokenFamilyId, " +
            "tokenHash='[REDACTED]', revoked=$revoked, expiresAt=$expiresAt, createdAt=$createdAt)"

    companion object {
        const val SHA256_HEX_LENGTH = 64

        fun issue(
            userId: UserId,
            tokenHash: String,
            now: Instant,
            ttl: Duration,
            tokenFamilyId: UUID = UuidV7.next(),
        ): RefreshToken {
            require(tokenHash.length == SHA256_HEX_LENGTH) {
                "Refresh token hash must be a $SHA256_HEX_LENGTH-character SHA-256 hex digest."
            }
            require(!ttl.isNegative && !ttl.isZero) {
                "Refresh token TTL must be strictly positive."
            }
            return RefreshToken(
                id = UuidV7.next(),
                userId = userId,
                tokenFamilyId = tokenFamilyId,
                tokenHash = tokenHash,
                revoked = false,
                expiresAt = now.plus(ttl),
                createdAt = now,
            )
        }
    }
}
