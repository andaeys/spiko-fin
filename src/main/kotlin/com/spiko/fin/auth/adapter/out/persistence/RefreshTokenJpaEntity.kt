package com.spiko.fin.auth.adapter.out.persistence

import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * JPA entity mapped to the `refresh_tokens` table (Flyway V1).
 */
@Entity
@Table(name = "refresh_tokens")
class RefreshTokenJpaEntity(
    id: UUID,
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Column(name = "token_family_id", nullable = false, updatable = false)
    val tokenFamilyId: UUID,
    @Column(name = "token_hash", nullable = false, unique = true, length = 64, updatable = false)
    val tokenHash: String,
    @Column(name = "revoked", nullable = false)
    var revoked: Boolean,
    @Column(name = "expires_at", nullable = false, updatable = false)
    val expiresAt: Instant,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    fun toDomain(): RefreshToken =
        RefreshToken(
            id = id,
            userId = UserId(userId),
            tokenFamilyId = tokenFamilyId,
            tokenHash = tokenHash,
            revoked = revoked,
            expiresAt = expiresAt,
            createdAt = createdAt,
        )

    companion object {
        fun fromDomain(
            token: RefreshToken,
            isNew: Boolean = !token.revoked,
        ): RefreshTokenJpaEntity =
            RefreshTokenJpaEntity(
                id = token.id,
                userId = token.userId.value,
                tokenFamilyId = token.tokenFamilyId,
                tokenHash = token.tokenHash,
                revoked = token.revoked,
                expiresAt = token.expiresAt,
                createdAt = token.createdAt,
                isNewRecord = isNew,
            )
    }
}
