package com.spiko.fin.shared.outbox

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.util.UUID

/**
 * Persistence gateway for transactional `outbox_events` records.
 */
@Repository
interface OutboxEventRepository : JpaRepository<OutboxEventEntity, UUID> {
    fun findTop100ByStatusOrderByCreatedAtAsc(
        status: OutboxEventStatus = OutboxEventStatus.PENDING,
    ): List<OutboxEventEntity>
}
