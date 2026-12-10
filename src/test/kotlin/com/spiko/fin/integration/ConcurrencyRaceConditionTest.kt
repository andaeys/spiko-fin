package com.spiko.fin.integration

import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@DisplayName("Phase 5 Cash Withdrawal Concurrency & Pessimistic Locking Integration Tests")
class ConcurrencyRaceConditionTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var stringRedisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @BeforeEach
    fun resetRateLimitBuckets() {
        val keys = stringRedisTemplate.keys("spiko:ratelimit:*")
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
    }

    @Test
    fun `20 concurrent 100 USD withdrawals on 1000 USD wallet allow exactly 10 and reject 10 cleanly`() {
        val (accountId, accessToken) = registerInvestorWallet("race-wd-${UuidV7.next()}@spiko.fin")
        fundWallet(accessToken)

        val requestSequence = AtomicInteger(0)
        val responses =
            runConcurrently(CONCURRENT_WITHDRAWALS) {
                val seq = requestSequence.incrementAndGet()
                postJson(
                    path = "/api/v1/accounts/withdraw",
                    payload = mapOf("amount" to WITHDRAW_AMOUNT, "currency" to "USD"),
                    bearerToken = accessToken,
                    idempotencyKey = "race-wd-$seq-${UuidV7.next()}",
                )
            }

        assertConcurrentOutcome(responses)
        assertZeroFinalBalanceAndReconciled(accountId)
    }

    private fun fundWallet(accessToken: String) {
        val depositRes =
            postJson(
                path = "/api/v1/accounts/deposit",
                payload = mapOf("amount" to INITIAL_DEPOSIT_AMOUNT, "currency" to "USD"),
                bearerToken = accessToken,
                idempotencyKey = "race-dep-${UuidV7.next()}",
            )
        assertThat(depositRes.first).isEqualTo(HttpStatus.OK)
    }

    private fun assertConcurrentOutcome(responses: List<Pair<HttpStatus, String>>) {
        val successes = responses.filter { it.first == HttpStatus.OK }
        val failures = responses.filter { it.first != HttpStatus.OK }

        assertThat(successes).hasSize(EXPECTED_SUCCESS_COUNT)
        assertThat(failures).hasSize(EXPECTED_FAILURE_COUNT)
        assertThat(failures).allSatisfy { (status, body) ->
            assertThat(status).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            val json = objectMapper.readTree(body)
            assertThat(json.path("success").asBoolean()).isFalse()
            assertThat(json.path("error").path("code").asString()).isEqualTo("INSUFFICIENT_FUNDS")
        }
    }

    private fun assertZeroFinalBalanceAndReconciled(accountId: UUID) {
        val persistedBalance =
            jdbcTemplate.queryForObject(
                "SELECT balance FROM cash_accounts WHERE id = ?",
                BigDecimal::class.java,
                accountId,
            )
        assertThat(persistedBalance).isEqualByComparingTo(BigDecimal("0.0000"))

        val ledgerCumulativeSum =
            jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(
                    SUM(CASE WHEN entry_type = 'CREDIT' THEN amount ELSE -amount END),
                    0
                )
                FROM ledger_entries
                WHERE account_id = ?
                """.trimIndent(),
                BigDecimal::class.java,
                accountId,
            )
        assertThat(ledgerCumulativeSum).isEqualByComparingTo(BigDecimal("0.0000"))

        val report = reconcileLedgerUseCase.reconcile()
        assertThat(report.balanced).isTrue()
    }

    private fun registerInvestorWallet(email: String): Pair<UUID, String> {
        val (status, body) =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Race Investor"),
            )
        assertThat(status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(body).path("data")
        return UUID.fromString(data.path("cashAccountId").asString()) to
            data.path("tokens").path("accessToken").asString()
    }

    private fun postJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
        idempotencyKey: String? = null,
    ): Pair<HttpStatus, String> =
        apiClient()
            .post()
            .uri(path)
            .contentType(MediaType.APPLICATION_JSON)
            .apply {
                if (bearerToken != null) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
                }
                if (idempotencyKey != null) {
                    header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                }
            }.body(objectMapper.writeValueAsString(payload))
            .exchange { _, res ->
                HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "")
            }

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
        private const val INITIAL_DEPOSIT_AMOUNT = "1000.00"
        private const val WITHDRAW_AMOUNT = "100.00"
        private const val CONCURRENT_WITHDRAWALS = 20
        private const val EXPECTED_SUCCESS_COUNT = 10
        private const val EXPECTED_FAILURE_COUNT = 10
    }
}
