package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.outbox.OutboxEventEntity
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import com.spiko.fin.shared.outbox.OutboxEventRepository
import com.spiko.fin.shared.outbox.OutboxEventStatus
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@DisplayName("OutboxEventPublisher Unit Tests")
class OutboxEventPublisherTest {
    private val objectMapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val fixedInstant = Instant.parse("2026-12-06T08:30:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val repository = mockk<OutboxEventRepository>()
    private val publisher =
        OutboxEventPublisher(
            outboxEventRepository = repository,
            objectMapper = objectMapper,
            clockProvider = clockProvider,
        )

    @Test
    fun `publish serializes payload, assigns UUIDv7 and PENDING status, and persists entity`() {
        val aggregateId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val payload = OrderExecutedPayload(orderId = aggregateId, netAmount = BigDecimal("501.2500"), currency = "USD")
        val savedSlot = slot<OutboxEventEntity>()

        every { repository.save(capture(savedSlot)) } answers { firstArg() }

        val result =
            publisher.publish(
                aggregateType = "INVESTMENT_ORDER",
                aggregateId = aggregateId,
                eventType = "OrderExecuted",
                payload = payload,
            )

        assertThat(result).isSameAs(savedSlot.captured)
        assertThat(result.id.version()).isEqualTo(7)
        assertThat(result.aggregateType).isEqualTo("INVESTMENT_ORDER")
        assertThat(result.aggregateId).isEqualTo(aggregateId)
        assertThat(result.eventType).isEqualTo("OrderExecuted")
        assertThat(result.status).isEqualTo(OutboxEventStatus.PENDING)
        assertThat(result.createdAt).isEqualTo(fixedInstant)

        val parsedTree = objectMapper.readTree(result.payload)
        assertThat(parsedTree.get("orderId").asString()).isEqualTo(aggregateId.toString())
        assertThat(parsedTree.get("currency").asString()).isEqualTo("USD")

        result.markPublished()
        assertThat(result.status).isEqualTo(OutboxEventStatus.PUBLISHED)
    }

    @Test
    fun `publish validates aggregateType and eventType bounds`() {
        val aggregateId = UUID.randomUUID()
        val payload = mapOf("ok" to true)

        assertThatThrownBy {
            publisher.publish(
                aggregateType = " ",
                aggregateId = aggregateId,
                eventType = "DepositCompleted",
                payload = payload,
            )
        }.isInstanceOf(IllegalArgumentException::class.java)

        assertThatThrownBy {
            publisher.publish(
                aggregateType = "A".repeat(65),
                aggregateId = aggregateId,
                eventType = "DepositCompleted",
                payload = payload,
            )
        }.isInstanceOf(IllegalArgumentException::class.java)

        assertThatThrownBy {
            publisher.publish(
                aggregateType = "CASH_ACCOUNT",
                aggregateId = aggregateId,
                eventType = "",
                payload = payload,
            )
        }.isInstanceOf(IllegalArgumentException::class.java)

        assertThatThrownBy {
            publisher.publish(
                aggregateType = "CASH_ACCOUNT",
                aggregateId = aggregateId,
                eventType = "E".repeat(101),
                payload = payload,
            )
        }.isInstanceOf(IllegalArgumentException::class.java)

        verify(exactly = 0) { repository.save(any()) }
    }

    data class OrderExecutedPayload(
        val orderId: UUID,
        val netAmount: BigDecimal,
        val currency: String,
    )
}
