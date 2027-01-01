package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.MissingHeaderException
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyClaimCommand
import com.spiko.fin.shared.idempotency.IdempotencyKeyEntity
import com.spiko.fin.shared.idempotency.IdempotencyRepository
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.idempotency.IdempotencyStatus
import com.spiko.fin.shared.idempotency.RequestHasher
import com.spiko.fin.shared.idempotency.execute
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@DisplayName("IdempotencyService Unit Tests")
class IdempotencyServiceTest {
    private val objectMapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val requestHasher = RequestHasher(objectMapper)
    private val fixedInstant = Instant.parse("2026-12-06T08:00:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val meterRegistry = SimpleMeterRegistry()
    private val fintechMetrics = FintechMetrics(meterRegistry)
    private val repository = mockk<IdempotencyRepository>()
    private val lockTimeoutQuery = mockk<Query> { every { executeUpdate() } returns 0 }
    private val entityManager =
        mockk<EntityManager> {
            every { createNativeQuery(match { it.contains("SET LOCAL lock_timeout") }) } returns lockTimeoutQuery
        }
    private val service =
        IdempotencyService(
            idempotencyRepository = repository,
            requestHasher = requestHasher,
            objectMapper = objectMapper,
            clockProvider = clockProvider,
            fintechMetrics = fintechMetrics,
            entityManager = entityManager,
        )

    private val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")

    @Test
    fun `execute claims new key, runs block once, persists completed JSON, and returns non-replayed result`() {
        val payload = SampleCommand(amount = BigDecimal("250.0000"), currency = "USD")
        val expectedResponse = SampleResponse(orderId = "ord-123", status = "EXECUTED")
        val cmdSlot = slot<IdempotencyClaimCommand>()
        val savedSlot = slot<IdempotencyKeyEntity>()

        every { repository.tryClaim(capture(cmdSlot)) } returns 1
        every { repository.findById(any()) } answers {
            val entity =
                inProgressEntity(
                    id = firstArg(),
                    key = "key-001",
                    hash = requestHasher.hash(payload),
                    expiresAt = cmdSlot.captured.expiresAt,
                )
            Optional.of(entity)
        }
        every { repository.save(capture(savedSlot)) } answers { firstArg() }

        val result =
            service.execute(
                IdempotencyRequest(
                    userId = userId,
                    idempotencyKey = "key-001",
                    operation = "buy_order",
                    requestPayload = payload,
                    responseStatus = 201,
                    ttl = Duration.ofHours(12),
                ),
            ) { expectedResponse }

        assertThat(result.replayed).isFalse()
        assertThat(result.responseStatus).isEqualTo(201)
        assertThat(result.body).isEqualTo(expectedResponse)
        assertThat(cmdSlot.captured.expiresAt).isEqualTo(fixedInstant.plus(Duration.ofHours(12)))
        assertThat(savedSlot.captured.id).isEqualTo(cmdSlot.captured.id)
        assertThat(savedSlot.captured.status).isEqualTo(IdempotencyStatus.COMPLETED)
        assertThat(savedSlot.captured.responseStatus).isEqualTo(201)
        assertThat(savedSlot.captured.responseBody).contains("\"orderId\":\"ord-123\"")
        assertThat(meterRegistry.find(FintechMetrics.METRIC_IDEMPOTENCY_REPLAYS).counter()).isNull()
        verifyOrder {
            entityManager.createNativeQuery(match { it.contains("SET LOCAL lock_timeout") })
            repository.tryClaim(any())
        }
    }

    @Test
    fun `execute rejects expired idempotency key instead of replaying cached response`() {
        val payload = SampleCommand(amount = BigDecimal("500.0000"), currency = "USD")
        val cachedResponse = SampleResponse(orderId = "ord-999", status = "EXECUTED")
        val existingEntity =
            IdempotencyKeyEntity(
                id = UUID.randomUUID(),
                userId = userId,
                idempotencyKey = "key-replay",
                requestHash = requestHasher.hash(payload),
                status = IdempotencyStatus.COMPLETED,
                responseStatus = 201,
                responseBody = objectMapper.writeValueAsString(cachedResponse),
                createdAt = fixedInstant.minusSeconds(30),
                expiresAt = fixedInstant.plusSeconds(3600),
            )

        every { repository.tryClaim(any()) } returns 0
        every { repository.findByUserIdAndIdempotencyKey(userId, "key-replay") } returns existingEntity

        var blockExecuted = false
        val result =
            service.execute(
                request =
                    IdempotencyRequest(
                        userId = userId,
                        idempotencyKey = "key-replay",
                        operation = "buy_order",
                        requestPayload = payload,
                        responseStatus = 201,
                    ),
                responseType = SampleResponse::class.java,
            ) {
                blockExecuted = true
                SampleResponse(orderId = "should-not-run", status = "FAILED")
            }

        assertThat(blockExecuted).isFalse()
        assertThat(result.replayed).isTrue()
        assertThat(result.responseStatus).isEqualTo(201)
        assertThat(result.body).isEqualTo(cachedResponse)
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_IDEMPOTENCY_REPLAYS)
                .tag("operation", "buy_order")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    @Test
    fun `execute throws IdempotencyKeyConflictException when same key is reused with different payload`() {
        val originalPayload = SampleCommand(amount = BigDecimal("100.0000"), currency = "USD")
        val alteredPayload = SampleCommand(amount = BigDecimal("999.0000"), currency = "USD")
        val existingEntity =
            IdempotencyKeyEntity(
                id = UUID.randomUUID(),
                userId = userId,
                idempotencyKey = "key-conflict",
                requestHash = requestHasher.hash(originalPayload),
                status = IdempotencyStatus.COMPLETED,
                responseStatus = 200,
                responseBody = """{"orderId":"ord-1","status":"EXECUTED"}""",
                createdAt = fixedInstant,
                expiresAt = fixedInstant.plusSeconds(3600),
            )

        every { repository.tryClaim(any()) } returns 0
        every { repository.findByUserIdAndIdempotencyKey(userId, "key-conflict") } returns existingEntity

        var blockExecuted = false
        assertThatThrownBy {
            service.execute(
                request =
                    IdempotencyRequest(
                        userId = userId,
                        idempotencyKey = "key-conflict",
                        operation = "deposit",
                        requestPayload = alteredPayload,
                    ),
                responseType = SampleResponse::class.java,
            ) {
                blockExecuted = true
                SampleResponse("x", "y")
            }
        }.isInstanceOf(IdempotencyKeyConflictException::class.java)

        assertThat(blockExecuted).isFalse()
        assertThat(meterRegistry.find(FintechMetrics.METRIC_IDEMPOTENCY_REPLAYS).counter()).isNull()
        verifyOrder {
            entityManager.createNativeQuery(match { it.contains("SET LOCAL lock_timeout") })
            repository.tryClaim(any())
        }
    }

    @Test
    fun `execute throws ConcurrentModificationException when matching key is still IN_PROGRESS or FAILED`() {
        val payload = SampleCommand(amount = BigDecimal("100.0000"), currency = "USD")
        val hash = requestHasher.hash(payload)

        listOf(IdempotencyStatus.IN_PROGRESS, IdempotencyStatus.FAILED).forEach { status ->
            val existingEntity =
                IdempotencyKeyEntity(
                    id = UUID.randomUUID(),
                    userId = userId,
                    idempotencyKey = "key-$status",
                    requestHash = hash,
                    status = status,
                    createdAt = fixedInstant,
                    expiresAt = fixedInstant.plusSeconds(3600),
                )
            every { repository.tryClaim(any()) } returns 0
            every { repository.findByUserIdAndIdempotencyKey(userId, "key-$status") } returns existingEntity

            assertThatThrownBy {
                service.execute(
                    request =
                        IdempotencyRequest(
                            userId = userId,
                            idempotencyKey = "key-$status",
                            operation = "withdraw",
                            requestPayload = payload,
                        ),
                    responseType = SampleResponse::class.java,
                ) {
                    SampleResponse("unused", "unused")
                }
            }.isInstanceOf(ConcurrentModificationException::class.java)
        }
    }

    @Test
    fun `execute validates idempotency key is present and at most 64 characters`() {
        val payload = mapOf("amount" to "10.00")

        listOf(null, "", "   ").forEach { blankKey ->
            assertThatThrownBy {
                service.execute(
                    request =
                        IdempotencyRequest(
                            userId = userId,
                            idempotencyKey = blankKey,
                            operation = "deposit",
                            requestPayload = payload,
                        ),
                    responseType = SampleResponse::class.java,
                ) {
                    SampleResponse("unused", "unused")
                }
            }.isInstanceOf(MissingHeaderException::class.java)
        }

        val tooLongKey = "a".repeat(65)
        assertThatThrownBy {
            service.execute(
                request =
                    IdempotencyRequest(
                        userId = userId,
                        idempotencyKey = tooLongKey,
                        operation = "deposit",
                        requestPayload = payload,
                    ),
                responseType = SampleResponse::class.java,
            ) {
                SampleResponse("unused", "unused")
            }
        }.isInstanceOf(ValidationException::class.java)

        verify(exactly = 0) { repository.tryClaim(any()) }
    }

    @Test
    fun `execute propagates execution block failures without marking key completed`() {
        val payload = mapOf("amount" to "100.00")
        every { repository.tryClaim(any()) } returns 1

        assertThatThrownBy {
            service.execute(
                request =
                    IdempotencyRequest(
                        userId = userId,
                        idempotencyKey = "key-fail",
                        operation = "withdraw",
                        requestPayload = payload,
                    ),
                responseType = SampleResponse::class.java,
            ) {
                error("Simulated domain failure")
            }
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Simulated domain failure")

        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `execute throws ConcurrentModificationException if conflicting key disappears before lookup`() {
        val payload = mapOf("amount" to "100.00")
        every { repository.tryClaim(any()) } returns 0
        every { repository.findByUserIdAndIdempotencyKey(userId, "key-gone") } returns null

        assertThatThrownBy {
            service.execute(
                request =
                    IdempotencyRequest(
                        userId = userId,
                        idempotencyKey = "key-gone",
                        operation = "withdraw",
                        requestPayload = payload,
                    ),
                responseType = SampleResponse::class.java,
            ) {
                SampleResponse("unused", "unused")
            }
        }.isInstanceOf(ConcurrentModificationException::class.java)
    }

    private fun inProgressEntity(
        id: UUID,
        key: String,
        hash: String,
        expiresAt: Instant,
    ): IdempotencyKeyEntity =
        IdempotencyKeyEntity(
            id = id,
            userId = userId,
            idempotencyKey = key,
            requestHash = hash,
            status = IdempotencyStatus.IN_PROGRESS,
            createdAt = fixedInstant,
            expiresAt = expiresAt,
        )

    data class SampleCommand(
        val amount: BigDecimal,
        val currency: String,
    )

    data class SampleResponse(
        val orderId: String,
        val status: String,
    )
}
