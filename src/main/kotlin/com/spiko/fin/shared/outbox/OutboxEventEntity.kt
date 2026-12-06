package com.spiko.fin.shared.outbox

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

enum class OutboxEventStatus {
    PENDING,
    PUBLISHED,
}

/**
 * JPA entity mapped to the `outbox_events` table (Flyway V6).
 * Persists domain events atomically inside the business transaction for reliable async relay.
 */
@Entity
@Table(name = "outbox_events")
class OutboxEventEntity(
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,
    @Column(name = "aggregate_type", nullable = false, length = 64, updatable = false)
    val aggregateType: String,
    @Column(name = "aggregate_id", nullable = false, updatable = false)
    val aggregateId: UUID,
    @Column(name = "event_type", nullable = false, length = 100, updatable = false)
    val eventType: String,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, columnDefinition = "jsonb", updatable = false)
    val payload: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: OutboxEventStatus = OutboxEventStatus.PENDING,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) {
    fun markPublished() {
        this.status = OutboxEventStatus.PUBLISHED
    }
}
