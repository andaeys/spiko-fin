package com.spiko.fin.integration

import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.idempotency.IdempotentResult
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@DisplayName("Phase 3 Transactional Idempotency & Outbox Atomicity Integration Tests")
class IdempotencyDuplicateTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var idempotencyService: IdempotencyService

    @Autowired
    private lateinit var outboxEventPublisher: OutboxEventPublisher

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Test
    fun `10 concurrent requests with same idempotency key execute block once and replay to remaining 9`() {
        val userId = insertTestUser()
        val idempotencyKey = "idem-concurrent-${UuidV7.next()}"
        val payload = OrderPayload(accountId = UuidV7.next(), amount = BigDecimal("500.0000"), currency = "USD")
        val expectedReceipt = OrderReceipt(orderId = "ord-${UuidV7.next()}", status = "EXECUTED")
        val executionCount = AtomicInteger(0)

        val results =
            runConcurrentIdempotentCalls(threadCount = CONCURRENT_THREADS) {
                executeOrder(
                    userId = userId,
                    idempotencyKey = idempotencyKey,
                    payload = payload,
                    responseStatus = CREATED_STATUS,
                ) {
                    executionCount.incrementAndGet()
                    Thread.sleep(CONCURRENT_WORK_SIMULATION_MS)
                    expectedReceipt
                }
            }

        assertThat(executionCount.get()).isEqualTo(1)
        assertThat(results).hasSize(CONCURRENT_THREADS)
        assertThat(results.count { !it.replayed }).isEqualTo(1)
        assertThat(results.count { it.replayed }).isEqualTo(CONCURRENT_THREADS - 1)
        assertThat(results).allSatisfy { result ->
            assertThat(result.body).isEqualTo(expectedReceipt)
            assertThat(result.responseStatus).isEqualTo(CREATED_STATUS)
        }
    }

    @Test
    fun `reusing same idempotency key with different payload throws IdempotencyKeyConflictException`() {
        val userId = insertTestUser()
        val idempotencyKey = "idem-conflict-${UuidV7.next()}"
        val accountId = UuidV7.next()
        val originalPayload = OrderPayload(accountId = accountId, amount = BigDecimal("100.0000"), currency = "USD")
        val alteredPayload = OrderPayload(accountId = accountId, amount = BigDecimal("999.0000"), currency = "USD")
        val executionCount = AtomicInteger(0)

        val firstResult =
            executeOrder(userId = userId, idempotencyKey = idempotencyKey, payload = originalPayload) {
                executionCount.incrementAndGet()
                OrderReceipt(orderId = "ord-1", status = "EXECUTED")
            }

        assertThat(firstResult.replayed).isFalse()

        assertThatThrownBy {
            executeOrder(userId = userId, idempotencyKey = idempotencyKey, payload = alteredPayload) {
                executionCount.incrementAndGet()
                OrderReceipt(orderId = "ord-2", status = "EXECUTED")
            }
        }.isInstanceOf(IdempotencyKeyConflictException::class.java)

        assertThat(executionCount.get()).isEqualTo(1)
    }

    @Test
    fun `failed execution rolls back idempotency key row and allows subsequent retry to succeed`() {
        val userId = insertTestUser()
        val idempotencyKey = "idem-retry-${UuidV7.next()}"
        val payload = OrderPayload(accountId = UuidV7.next(), amount = BigDecimal("250.0000"), currency = "USD")
        val expectedReceipt = OrderReceipt(orderId = "ord-retry-ok", status = "EXECUTED")

        assertThatThrownBy {
            executeOrder(userId = userId, idempotencyKey = idempotencyKey, payload = payload) {
                error("Simulated transient execution failure")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        val rowsAfterFailure =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                Int::class.java,
                userId,
                idempotencyKey,
            )
        assertThat(rowsAfterFailure).isEqualTo(0)

        val retryResult =
            executeOrder(userId = userId, idempotencyKey = idempotencyKey, payload = payload) {
                expectedReceipt
            }

        assertThat(retryResult.replayed).isFalse()
        assertThat(retryResult.body).isEqualTo(expectedReceipt)

        val persistedStatus =
            jdbcTemplate.queryForObject(
                "SELECT status FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                String::class.java,
                userId,
                idempotencyKey,
            )
        assertThat(persistedStatus).isEqualTo("COMPLETED")
    }

    @Test
    fun `outbox event persists on transaction commit and rolls back when transaction throws`() {
        val committedAggregateId = UuidV7.next()
        val published =
            transactionTemplate.execute {
                outboxEventPublisher.publish(
                    aggregateType = "CASH_ACCOUNT",
                    aggregateId = committedAggregateId,
                    eventType = "DepositCompleted",
                    payload = mapOf("amount" to "100.0000", "currency" to "USD"),
                )
            }

        assertThat(published).isNotNull
        val committedCount =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'PENDING'",
                Int::class.java,
                committedAggregateId,
            )
        assertThat(committedCount).isEqualTo(1)

        val rolledBackAggregateId = UuidV7.next()
        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                outboxEventPublisher.publish(
                    aggregateType = "CASH_ACCOUNT",
                    aggregateId = rolledBackAggregateId,
                    eventType = "DepositFailed",
                    payload = mapOf("amount" to "50.0000", "currency" to "USD"),
                )
                error("Simulated failure triggering transaction rollback")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        val rolledBackCount =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Int::class.java,
                rolledBackAggregateId,
            )
        assertThat(rolledBackCount).isEqualTo(0)
    }

    private fun executeOrder(
        userId: UUID,
        idempotencyKey: String,
        payload: OrderPayload,
        responseStatus: Int = IdempotencyRequest.DEFAULT_RESPONSE_STATUS,
        block: () -> OrderReceipt,
    ): IdempotentResult<OrderReceipt> =
        idempotencyService.execute(
            request =
                IdempotencyRequest(
                    userId = userId,
                    idempotencyKey = idempotencyKey,
                    operation = "place_order",
                    requestPayload = payload,
                    responseStatus = responseStatus,
                ),
            responseType = OrderReceipt::class.java,
            block = block,
        )

    private fun insertTestUser(): UUID {
        val userId = UuidV7.next()
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role, status)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                userId,
                "idem-test-$userId@spiko.test",
                "argon2id-test-hash",
                "Integration Test User",
                "USER",
                "ACTIVE",
            )
        }
        return userId
    }

    private fun <T : Any> runConcurrentIdempotentCalls(
        threadCount: Int,
        action: () -> IdempotentResult<T>,
    ): List<IdempotentResult<T>> {
        val executor = Executors.newFixedThreadPool(threadCount)
        val readyLatch = CountDownLatch(threadCount)
        val startLatch = CountDownLatch(1)

        return try {
            val futures =
                (1..threadCount).map {
                    executor.submit(
                        Callable {
                            readyLatch.countDown()
                            check(readyLatchAwait(startLatch)) { "Timed out waiting for concurrent start gate" }
                            action()
                        },
                    )
                }
            check(readyLatch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Timed out waiting for worker threads to become ready"
            }
            startLatch.countDown()
            futures.map { it.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun readyLatchAwait(latch: CountDownLatch): Boolean = latch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)

    data class OrderPayload(
        val accountId: UUID,
        val amount: BigDecimal,
        val currency: String,
    )

    data class OrderReceipt(
        val orderId: String,
        val status: String,
    )

    companion object {
        private const val CONCURRENT_THREADS = 10
        private const val CONCURRENT_WORK_SIMULATION_MS = 30L
        private const val CREATED_STATUS = 201
        private const val LATCH_TIMEOUT_SECONDS = 10L
        private const val FUTURE_TIMEOUT_SECONDS = 30L
    }
}
