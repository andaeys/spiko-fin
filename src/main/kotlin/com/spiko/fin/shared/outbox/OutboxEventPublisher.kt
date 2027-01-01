package com.spiko.fin.shared.outbox

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.UuidV7
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Publishes domain events into the transactional `outbox_events` table.
 * Requires an active database transaction (`Propagation.MANDATORY`) so event persistence is
 * strictly atomic with the triggering domain state change.
 */
@Service
class OutboxEventPublisher(
    private val outboxEventRepository: OutboxEventRepository,
    private val objectMapper: ObjectMapper,
    private val clockProvider: ClockProvider,
) {
    private val log = KotlinLogging.logger {}

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    fun publish(
        aggregateType: String,
        aggregateId: UUID,
        eventType: String,
        payload: Any,
    ): OutboxEventEntity {
        require(aggregateType.isNotBlank() && aggregateType.length <= MAX_AGGREGATE_TYPE_LENGTH) {
            "aggregateType must be non-blank and at most $MAX_AGGREGATE_TYPE_LENGTH characters."
        }
        require(eventType.isNotBlank() && eventType.length <= MAX_EVENT_TYPE_LENGTH) {
            "eventType must be non-blank and at most $MAX_EVENT_TYPE_LENGTH characters."
        }

        val serializedPayload = objectMapper.writeValueAsString(payload)
        val event =
            OutboxEventEntity(
                id = UuidV7.next(),
                aggregateType = aggregateType,
                aggregateId = aggregateId,
                eventType = eventType,
                payload = serializedPayload,
                status = OutboxEventStatus.PENDING,
                createdAt = clockProvider.now(),
            )

        val saved = outboxEventRepository.save(event)
        log.debug {
            "Enqueued outbox event id=${saved.id} type=${saved.eventType} " +
                "aggregate=${saved.aggregateType}:${saved.aggregateId}"
        }
        return saved
    }

    companion object {
        private const val MAX_AGGREGATE_TYPE_LENGTH = 64
        private const val MAX_EVENT_TYPE_LENGTH = 100
    }
}
