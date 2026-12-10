package com.spiko.fin.integration

import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.core.instrument.MeterRegistry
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
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.util.UUID

@DisplayName("Phase 5 Cash Wallet & Ledger End-to-End Integration Tests")
class CashWalletIntegrationTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var stringRedisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @Autowired
    private lateinit var meterRegistry: MeterRegistry

    @BeforeEach
    fun resetRateLimitBuckets() {
        val keys = stringRedisTemplate.keys("spiko:ratelimit:*")
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
    }

    @Test
    fun `cash wallet lifecycle covers deposit, idempotency replay and conflicts, withdrawal, freeze, and ledger`() {
        val wallet = registerInvestorWallet("wallet-${UuidV7.next()}@spiko.fin")
        verifyInitialWalletBalance(wallet.accessToken, wallet.accountId)

        val depositKey = "dep-${UuidV7.next()}"
        verifyDepositAndIdempotency(wallet.accessToken, wallet.accountId, depositKey)
        verifyWithdrawAndInsufficientFunds(wallet.accessToken, wallet.accountId)
        verifyFrozenAccountRejectsMutations(wallet.accessToken, wallet.accountId)
        verifyPaginatedLedgerHistory(wallet.accessToken)
    }

    @Test
    fun `reconcile endpoint returns balanced true for ADMIN and AUDITOR and 403 for INVESTOR`() {
        val wallet = registerInvestorWallet("reconcile-inv-${UuidV7.next()}@spiko.fin")
        val adminToken = seedUserAndLogin("reconcile-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val auditorToken = seedUserAndLogin("reconcile-auditor-${UuidV7.next()}@spiko.fin", "AUDITOR")

        listOf(adminToken, auditorToken).forEach { privilegedToken ->
            val res = getWithBearer("/api/v1/admin/ledger/reconcile", privilegedToken)
            assertThat(res.status).isEqualTo(HttpStatus.OK)
            val json = objectMapper.readTree(res.body)
            assertThat(json.path("success").asBoolean()).isTrue()
            assertThat(json.path("data").path("balanced").asBoolean()).isTrue()
        }

        val investorRes = getWithBearer("/api/v1/admin/ledger/reconcile", wallet.accessToken)
        assertThat(investorRes.status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(textAt(objectMapper.readTree(investorRes.body), "error", "code")).isEqualTo("FORBIDDEN")
    }

    @Test
    fun `reconcileLedgerUseCase detects balance drift and increments counter inside rolled-back transaction`() {
        val wallet = registerInvestorWallet("drift-${UuidV7.next()}@spiko.fin")
        val counter = meterRegistry.counter(FintechMetrics.METRIC_RECONCILIATION_FAILURES)
        val failuresBefore = counter.count()

        transactionTemplate.execute { status ->
            status.setRollbackOnly()
            jdbcTemplate.update(
                "UPDATE cash_accounts SET balance = balance + ? WHERE id = ?",
                DRIFT_AMOUNT,
                wallet.accountId,
            )

            val report = reconcileLedgerUseCase.reconcile()
            assertThat(report.balanced).isFalse()
            assertThat(report.accountDiscrepancies.map { it.accountId }).contains(AccountId(wallet.accountId))
        }

        assertThat(counter.count() - failuresBefore).isEqualTo(1.0)
        val restoredBalance = queryAccountBalance(wallet.accountId)
        assertThat(restoredBalance).isEqualByComparingTo(BigDecimal("0.0000"))
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    private fun verifyInitialWalletBalance(
        accessToken: String,
        accountId: UUID,
    ) {
        val res = getWithBearer("/api/v1/accounts/me", accessToken)
        assertThat(res.status).isEqualTo(HttpStatus.OK)
        val data = objectMapper.readTree(res.body).path("data")
        assertThat(data.path("accountId").asString()).isEqualTo(accountId.toString())
        assertThat(data.path("currency").asString()).isEqualTo("USD")
        assertThat(data.path("balance").asString()).isEqualTo("0.0000")
        assertThat(data.path("status").asString()).isEqualTo("ACTIVE")
    }

    private fun verifyDepositAndIdempotency(
        accessToken: String,
        accountId: UUID,
        depositKey: String,
    ) {
        val depositPayload = mapOf("amount" to "1000.00", "currency" to "USD", "description" to "Initial wire")
        val first = postJson("/api/v1/accounts/deposit", depositPayload, accessToken, depositKey)
        assertThat(first.status).isEqualTo(HttpStatus.OK)
        assertThat(first.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isNull()
        val firstData = objectMapper.readTree(first.body).path("data")
        assertThat(firstData.path("balanceAfter").asString()).isEqualTo("1000.0000")
        assertThat(firstData.path("replayed").asBoolean()).isFalse()

        val replay = postJson("/api/v1/accounts/deposit", depositPayload, accessToken, depositKey)
        assertThat(replay.status).isEqualTo(HttpStatus.OK)
        assertThat(replay.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isEqualTo("true")
        val replayData = objectMapper.readTree(replay.body).path("data")
        assertThat(replayData.path("replayed").asBoolean()).isTrue()
        assertThat(replayData.path("transactionId").asString()).isEqualTo(firstData.path("transactionId").asString())

        assertThat(queryAccountBalance(accountId)).isEqualByComparingTo(BigDecimal("1000.0000"))
        assertThat(countAccountLedgerTransactions(accountId)).isEqualTo(1)

        val diffAmountRes =
            postJson(
                "/api/v1/accounts/deposit",
                mapOf("amount" to "500.00", "currency" to "USD"),
                accessToken,
                depositKey,
            )
        assertErrorCode(diffAmountRes, HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_CONFLICT")

        val crossOpRes =
            postJson(
                "/api/v1/accounts/withdraw",
                mapOf("amount" to "1000.00", "currency" to "USD"),
                accessToken,
                depositKey,
            )
        assertErrorCode(crossOpRes, HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_CONFLICT")
    }

    private fun verifyWithdrawAndInsufficientFunds(
        accessToken: String,
        accountId: UUID,
    ) {
        val withdrawRes =
            postJson(
                "/api/v1/accounts/withdraw",
                mapOf("amount" to "250.00", "currency" to "USD", "description" to "Partial payout"),
                accessToken,
                "wd-${UuidV7.next()}",
            )
        assertThat(withdrawRes.status).isEqualTo(HttpStatus.OK)
        val withdrawData = objectMapper.readTree(withdrawRes.body).path("data")
        assertThat(withdrawData.path("balanceAfter").asString()).isEqualTo("750.0000")

        val overWithdrawRes =
            postJson(
                "/api/v1/accounts/withdraw",
                mapOf("amount" to "800.00", "currency" to "USD"),
                accessToken,
                "wd-over-${UuidV7.next()}",
            )
        assertErrorCode(overWithdrawRes, HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS")
        assertThat(queryAccountBalance(accountId)).isEqualByComparingTo(BigDecimal("750.0000"))
    }

    private fun verifyFrozenAccountRejectsMutations(
        accessToken: String,
        accountId: UUID,
    ) {
        updateAccountStatus(accountId, "FROZEN")
        try {
            val frozenDeposit =
                postJson(
                    "/api/v1/accounts/deposit",
                    mapOf("amount" to "10.00", "currency" to "USD"),
                    accessToken,
                    "frozen-dep-${UuidV7.next()}",
                )
            assertErrorCode(frozenDeposit, HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_FROZEN")

            val frozenWithdraw =
                postJson(
                    "/api/v1/accounts/withdraw",
                    mapOf("amount" to "10.00", "currency" to "USD"),
                    accessToken,
                    "frozen-wd-${UuidV7.next()}",
                )
            assertErrorCode(frozenWithdraw, HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_FROZEN")
        } finally {
            updateAccountStatus(accountId, "ACTIVE")
        }
    }

    private fun verifyPaginatedLedgerHistory(accessToken: String) {
        val page0Res = getWithBearer("/api/v1/ledger/me?page=0&size=1", accessToken)
        assertThat(page0Res.status).isEqualTo(HttpStatus.OK)
        val page0Data = objectMapper.readTree(page0Res.body).path("data")
        assertLedgerPageMeta(page0Data.path("pagination"), page = 0, hasNext = true, hasPrevious = false)
        val newestItem = page0Data.path("items").get(0)
        assertThat(newestItem.path("referenceType").asString()).isEqualTo("WITHDRAW")
        assertThat(newestItem.path("entryType").asString()).isEqualTo("DEBIT")
        assertThat(newestItem.path("amount").asString()).isEqualTo("250.0000")
        assertThat(newestItem.path("balanceAfter").asString()).isEqualTo("750.0000")

        val page1Res = getWithBearer("/api/v1/ledger/me?page=1&size=1", accessToken)
        assertThat(page1Res.status).isEqualTo(HttpStatus.OK)
        val page1Data = objectMapper.readTree(page1Res.body).path("data")
        assertLedgerPageMeta(page1Data.path("pagination"), page = 1, hasNext = false, hasPrevious = true)
        val oldestItem = page1Data.path("items").get(0)
        assertThat(oldestItem.path("referenceType").asString()).isEqualTo("DEPOSIT")
        assertThat(oldestItem.path("entryType").asString()).isEqualTo("CREDIT")
        assertThat(oldestItem.path("amount").asString()).isEqualTo("1000.0000")
        assertThat(oldestItem.path("balanceAfter").asString()).isEqualTo("1000.0000")
    }

    private fun assertLedgerPageMeta(
        pagination: JsonNode,
        page: Int,
        hasNext: Boolean,
        hasPrevious: Boolean,
    ) {
        assertThat(pagination.path("page").asInt()).isEqualTo(page)
        assertThat(pagination.path("size").asInt()).isEqualTo(1)
        assertThat(pagination.path("totalElements").asLong()).isEqualTo(2L)
        assertThat(pagination.path("totalPages").asInt()).isEqualTo(2)
        assertThat(pagination.path("hasNext").asBoolean()).isEqualTo(hasNext)
        assertThat(pagination.path("hasPrevious").asBoolean()).isEqualTo(hasPrevious)
    }

    private fun registerInvestorWallet(email: String): RegisteredWallet {
        val res =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Wallet Investor"),
            )
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(res.body).path("data")
        return RegisteredWallet(
            accountId = UUID.fromString(data.path("cashAccountId").asString()),
            accessToken = data.path("tokens").path("accessToken").asString(),
        )
    }

    private fun seedUserAndLogin(
        email: String,
        role: String,
    ): String {
        val encoded = checkNotNull(passwordEncoder.encode(DEFAULT_PASSWORD))
        val userId = UuidV7.next()
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role, status)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE')
                """.trimIndent(),
                userId,
                email.lowercase(),
                encoded,
                "Seeded $role",
                role,
            )
        }
        val loginRes = postJson("/api/v1/auth/login", mapOf("email" to email, "password" to DEFAULT_PASSWORD))
        assertThat(loginRes.status).isEqualTo(HttpStatus.OK)
        return textAt(objectMapper.readTree(loginRes.body), "data", "tokens", "accessToken")
    }

    private fun updateAccountStatus(
        accountId: UUID,
        status: String,
    ) {
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update("UPDATE cash_accounts SET status = ? WHERE id = ?", status, accountId)
        }
    }

    private fun queryAccountBalance(accountId: UUID): BigDecimal =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT balance FROM cash_accounts WHERE id = ?",
                BigDecimal::class.java,
                accountId,
            ),
        )

    private fun countAccountLedgerTransactions(accountId: UUID): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT transaction_id) FROM ledger_entries WHERE account_id = ?",
                Int::class.java,
                accountId,
            ),
        )

    private fun assertErrorCode(
        res: HttpResult,
        expectedStatus: HttpStatus,
        expectedCode: String,
    ) {
        assertThat(res.status).isEqualTo(expectedStatus)
        val json = objectMapper.readTree(res.body)
        assertThat(json.path("success").asBoolean()).isFalse()
        assertThat(textAt(json, "error", "code")).isEqualTo(expectedCode)
    }

    private fun postJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
        idempotencyKey: String? = null,
    ): HttpResult =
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
                HttpResult(
                    status = HttpStatus.valueOf(res.statusCode.value()),
                    headers = res.headers,
                    body = res.bodyTo(String::class.java) ?: "",
                )
            }

    private fun getWithBearer(
        path: String,
        bearerToken: String,
    ): HttpResult =
        apiClient()
            .get()
            .uri(path)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
            .exchange { _, res ->
                HttpResult(
                    status = HttpStatus.valueOf(res.statusCode.value()),
                    headers = res.headers,
                    body = res.bodyTo(String::class.java) ?: "",
                )
            }

    private fun textAt(
        root: JsonNode,
        vararg segments: String,
    ): String = segments.fold(root) { node, seg -> node.path(seg) }.asString()

    private data class HttpResult(
        val status: HttpStatus,
        val headers: HttpHeaders,
        val body: String,
    )

    private data class RegisteredWallet(
        val accountId: UUID,
        val accessToken: String,
    )

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
        private val DRIFT_AMOUNT = BigDecimal("50.0000")
    }
}
