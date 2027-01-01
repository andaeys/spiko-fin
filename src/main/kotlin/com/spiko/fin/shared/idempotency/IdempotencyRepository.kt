package com.spiko.fin.shared.idempotency

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

/**
 * Parameter object for atomically claiming an idempotency key row.
 */
data class IdempotencyClaimCommand(
    val id: UUID,
    val userId: UUID,
    val idempotencyKey: String,
    val requestHash: String,
    val createdAt: Instant,
    val expiresAt: Instant,
)

/**
 * Persistence gateway for PostgreSQL-backed transactional idempotency keys.
 */
@Repository
interface IdempotencyRepository : JpaRepository<IdempotencyKeyEntity, UUID> {
    @Modifying
    @Query(
        value = """
            INSERT INTO idempotency_keys (
                id,
                user_id,
                idempotency_key,
                request_hash,
                status,
                created_at,
                expires_at
            ) VALUES (
                :#{#cmd.id},
                :#{#cmd.userId},
                :#{#cmd.idempotencyKey},
                :#{#cmd.requestHash},
                'IN_PROGRESS',
                :#{#cmd.createdAt},
                :#{#cmd.expiresAt}
            )
            ON CONFLICT (user_id, idempotency_key) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun tryClaim(
        @Param("cmd") cmd: IdempotencyClaimCommand,
    ): Int

    fun findByUserIdAndIdempotencyKey(
        userId: UUID,
        idempotencyKey: String,
    ): IdempotencyKeyEntity?

    @Modifying
    @Query(
        value = """
            DELETE FROM idempotency_keys
            WHERE id IN (
                SELECT id
                FROM idempotency_keys
                WHERE expires_at <= :cutoff
                LIMIT :batchSize
            )
        """,
        nativeQuery = true,
    )
    fun deleteExpiredBatch(
        @Param("cutoff") cutoff: Instant,
        @Param("batchSize") batchSize: Int,
    ): Int
}
