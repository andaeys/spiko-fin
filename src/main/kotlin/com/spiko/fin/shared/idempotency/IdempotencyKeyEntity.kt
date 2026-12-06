package com.spiko.fin.shared.idempotency

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

enum class IdempotencyStatus {
    IN_PROGRESS,
    COMPLETED,
    FAILED,
}

/**
 * JPA entity mapped to the `idempotency_keys` table (Flyway V6).
 * Tracks atomic claim state, canonical request SHA-256 hash, and cached JSON response.
 */
@Entity
@Table(name = "idempotency_keys")
class IdempotencyKeyEntity(
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Column(name = "idempotency_key", nullable = false, length = 64, updatable = false)
    val idempotencyKey: String,
    @Column(name = "request_hash", nullable = false, length = 64, updatable = false)
    val requestHash: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: IdempotencyStatus = IdempotencyStatus.IN_PROGRESS,
    @Column(name = "response_status")
    var responseStatus: Int? = null,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_body", columnDefinition = "jsonb")
    var responseBody: String? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,
) {
    fun markCompleted(
        responseStatus: Int,
        responseBody: String,
    ) {
        this.status = IdempotencyStatus.COMPLETED
        this.responseStatus = responseStatus
        this.responseBody = responseBody
    }

    fun markFailed(
        responseStatus: Int? = null,
        responseBody: String? = null,
    ) {
        this.status = IdempotencyStatus.FAILED
        this.responseStatus = responseStatus
        this.responseBody = responseBody
    }
}
