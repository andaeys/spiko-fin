package com.spiko.fin.integration

import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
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
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@DisplayName("Phase 8 Full-System Stress & V7 DB Hardening Constraint Verification")
class FullSystemStressIntegrationTest : BaseIntegrationTest() {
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
    private lateinit var meterRegistry: MeterRegistry

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @BeforeEach
    fun resetRateLimitBuckets() {
        deleteRedisKeys("spiko:ratelimit:*")
    }

    @AfterEach
    fun cleanupTestProducts() {
        transactionTemplate.executeWithoutResult {
            val testIds =
                jdbcTemplate.queryForList(
                    "SELECT id FROM investment_products WHERE code LIKE 'IT-STRESS-%'",
                    UUID::class.java,
                )
            if (testIds.isNotEmpty()) {
                val ph = testIds.joinToString(",") { "?" }
                val args = testIds.toTypedArray()
                val orderIds =
                    jdbcTemplate.queryForList(
                        "SELECT id FROM investment_orders WHERE product_id IN ($ph)",
                        UUID::class.java,
                        *args,
                    )
                if (orderIds.isNotEmpty()) {
                    val oph = orderIds.joinToString(",") { "?" }
                    jdbcTemplate.update(
                        "DELETE FROM outbox_events WHERE aggregate_id IN ($oph)",
                        *orderIds.toTypedArray(),
                    )
                }
                jdbcTemplate.update("DELETE FROM investment_orders WHERE product_id IN ($ph)", *args)
                jdbcTemplate.update("DELETE FROM portfolio_holdings WHERE product_id IN ($ph)", *args)
                jdbcTemplate.update("DELETE FROM product_price_history WHERE product_id IN ($ph)", *args)
                jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN ($ph)", *args)
                jdbcTemplate.update("DELETE FROM investment_products WHERE id IN ($ph)", *args)
            }
        }
        deleteRedisKeys("spiko:cache:product-*")
    }

    @Test
    fun `multi-investor mixed trading, wallet, NAV updates, replays, and reads stay consistent with zero deadlocks`() {
        val adminToken = seedAdminAndLogin("stress-admin-${UuidV7.next()}@spiko.fin")
        val feeProduct = createProduct(adminToken, uniqueCode("FEE"), ProductType.MONEY_MARKET, "100.00000000", 25)
        val zeroFeeProduct = createProduct(adminToken, uniqueCode("ZFE"), ProductType.GOLD, "50.00000000", 0)
        val investors = (1..INVESTOR_COUNT).map { prepareInvestor(it, feeProduct, zeroFeeProduct) }

        val deadlocksBefore = queryDeadlockCount()
        val metricsBefore = captureMetrics()
        val results = runTasksConcurrently(buildStormTasks(adminToken, feeProduct, zeroFeeProduct, investors))

        assertStormOutcomes(results, feeProduct, zeroFeeProduct)
        assertZeroDeadlocks(deadlocksBefore)
        assertWalletBalancesMatchLedger(investors)
        assertHoldingInvariants(listOf(feeProduct.id, zeroFeeProduct.id))
        assertLedgerBalanced()
        assertMetricDeltas(metricsBefore, results)
    }

    @Test
    fun `V7 PostgreSQL constraints and partial index enforce order and holding invariants`() {
        val fixture = createConstraintProbeFixture()
        val probe = V7ConstraintProbe(jdbcTemplate, transactionTemplate)
        probe.verifyAll(fixture)
        assertLedgerBalanced()
    }

    private fun prepareInvestor(
        index: Int,
        feeProduct: ProductRef,
        zeroFeeProduct: ProductRef,
    ): InvestorFixture {
        val (userId, accountId, token) = registerInvestor("stress-inv-$index-${UuidV7.next()}@spiko.fin")
        val depRes = postDeposit(token, "1000.00", "stress-seed-dep-$index-${UuidV7.next()}")
        assertThat(depRes.status).isEqualTo(HttpStatus.OK)

        val replayKey = "stress-replay-$index-${UuidV7.next()}"
        assertThat(postBuy(token, feeProduct.id, "200.00", replayKey).status).isEqualTo(HttpStatus.CREATED)
        val zfeKey = "stress-seed-zfe-$index-${UuidV7.next()}"
        assertThat(postBuy(token, zeroFeeProduct.id, "100.00", zfeKey).status).isEqualTo(HttpStatus.CREATED)

        return InvestorFixture(index, userId, accountId, token, replayKey)
    }

    private fun buildStormTasks(
        adminToken: String,
        feeProduct: ProductRef,
        zeroFeeProduct: ProductRef,
        investors: List<InvestorFixture>,
    ): List<() -> OpOutcome> {
        val investorTasks =
            investors.flatMap { inv ->
                val i = inv.index
                listOf(
                    op(OpKind.DEPOSIT) { postDeposit(inv.token, "100.00", "st-dep-$i-${UuidV7.next()}") },
                    op(OpKind.WITHDRAW) { postWithdraw(inv.token, "25.00", "st-wd-$i-${UuidV7.next()}") },
                    op(OpKind.BUY_FEE) { postBuy(inv.token, feeProduct.id, "100.00", "st-bf-$i-${UuidV7.next()}") },
                    op(OpKind.BUY_ZERO) { postBuy(inv.token, zeroFeeProduct.id, "50.00", "st-bz-$i-${UuidV7.next()}") },
                    op(OpKind.SELL_FEE) {
                        postSell(inv.token, feeProduct.id, "0.50000000", "st-sf-$i-${UuidV7.next()}")
                    },
                    op(OpKind.SELL_ZERO) {
                        postSell(inv.token, zeroFeeProduct.id, "0.50000000", "st-sz-$i-${UuidV7.next()}")
                    },
                    op(OpKind.REPLAY_BUY) { postBuy(inv.token, feeProduct.id, "200.00", inv.replayBuyKey) },
                    op(OpKind.READ_PORTFOLIO) { get("/api/v1/portfolio", inv.token) },
                    op(OpKind.READ_LEDGER) { get("/api/v1/ledger/me?page=0&size=20", inv.token) },
                )
            }
        val adminTasks =
            listOf(
                op(OpKind.NAV_FEE) { patchNav(adminToken, feeProduct.id, "105.00000000", 0) },
                op(OpKind.NAV_FEE) { patchNav(adminToken, feeProduct.id, "110.00000000", 0) },
                op(OpKind.NAV_ZERO) { patchNav(adminToken, zeroFeeProduct.id, "55.00000000", 0) },
                op(OpKind.NAV_ZERO) { patchNav(adminToken, zeroFeeProduct.id, "60.00000000", 0) },
            )
        return investorTasks + adminTasks
    }

    private fun op(
        kind: OpKind,
        block: () -> HttpResult,
    ): () -> OpOutcome = { OpOutcome(kind = kind, result = block()) }

    private fun assertStormOutcomes(
        results: List<OpOutcome>,
        feeProduct: ProductRef,
        zeroFeeProduct: ProductRef,
    ) {
        assertThat(results).hasSize(EXPECTED_TOTAL_OPS)
        results.forEach { o ->
            assertThat(o.result.status.value())
                .withFailMessage("Unexpected 5xx for %s: %s %s", o.kind, o.result.status, o.result.body)
                .isLessThan(HttpStatus.INTERNAL_SERVER_ERROR.value())
        }
        assertExpectedStatus(results, OpKind.DEPOSIT, HttpStatus.OK)
        assertExpectedStatus(results, OpKind.WITHDRAW, HttpStatus.OK)
        assertExpectedStatus(results, OpKind.BUY_FEE, HttpStatus.CREATED)
        assertExpectedStatus(results, OpKind.BUY_ZERO, HttpStatus.CREATED)
        assertExpectedStatus(results, OpKind.SELL_FEE, HttpStatus.CREATED)
        assertExpectedStatus(results, OpKind.SELL_ZERO, HttpStatus.CREATED)
        assertExpectedStatus(results, OpKind.READ_PORTFOLIO, HttpStatus.OK)
        assertExpectedStatus(results, OpKind.READ_LEDGER, HttpStatus.OK)

        val replays = results.filter { it.kind == OpKind.REPLAY_BUY }
        assertThat(replays).hasSize(INVESTOR_COUNT)
        replays.forEach {
            assertThat(it.result.status).isEqualTo(HttpStatus.CREATED)
            assertThat(it.result.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isEqualTo("true")
        }
        assertNavUpdateContest(results, OpKind.NAV_FEE, feeProduct.code)
        assertNavUpdateContest(results, OpKind.NAV_ZERO, zeroFeeProduct.code)
        results.filter { it.kind == OpKind.READ_PORTFOLIO || it.kind == OpKind.READ_LEDGER }.forEach {
            assertThat(objectMapper.readTree(it.result.body).path("success").asBoolean()).isTrue()
        }
    }

    private fun assertExpectedStatus(
        results: List<OpOutcome>,
        kind: OpKind,
        expectedStatus: HttpStatus,
    ) {
        val subset = results.filter { it.kind == kind }
        assertThat(subset).hasSize(INVESTOR_COUNT)
        subset.forEach {
            assertThat(it.result.status)
                .withFailMessage("Unexpected status for %s: %s %s", kind, it.result.status, it.result.body)
                .isEqualTo(expectedStatus)
        }
    }

    private fun assertNavUpdateContest(
        results: List<OpOutcome>,
        kind: OpKind,
        productCode: String,
    ) {
        val statuses = results.filter { it.kind == kind }.map { it.result.status }
        assertThat(statuses)
            .withFailMessage("Expected 200 OK + 409 CONFLICT for %s (%s), got %s", kind, productCode, statuses)
            .containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT)
    }

    private fun assertZeroDeadlocks(deadlocksBefore: Long) {
        val deadlocksAfter = queryDeadlockCount()
        assertThat(deadlocksAfter - deadlocksBefore)
            .withFailMessage("PostgreSQL deadlocks occurred: before=%d after=%d", deadlocksBefore, deadlocksAfter)
            .isEqualTo(0L)
    }

    private fun assertWalletBalancesMatchLedger(investors: List<InvestorFixture>) {
        investors.forEach { inv ->
            val dbBalance =
                checkNotNull(
                    jdbcTemplate.queryForObject(
                        "SELECT balance FROM cash_accounts WHERE id = ?",
                        BigDecimal::class.java,
                        inv.cashAccountId,
                    ),
                )
            val ledgerBalance =
                checkNotNull(
                    jdbcTemplate.queryForObject(
                        """
                        SELECT COALESCE(SUM(CASE WHEN entry_type = 'CREDIT' THEN amount ELSE -amount END), 0)
                        FROM ledger_entries WHERE account_id = ?
                        """.trimIndent(),
                        BigDecimal::class.java,
                        inv.cashAccountId,
                    ),
                )
            assertThat(dbBalance).isGreaterThanOrEqualTo(BigDecimal.ZERO)
            assertThat(dbBalance)
                .withFailMessage("Wallet mismatch investor %d: db=%s ledger=%s", inv.index, dbBalance, ledgerBalance)
                .isEqualByComparingTo(ledgerBalance)
        }
    }

    private fun assertHoldingInvariants(productIds: List<UUID>) {
        val ph = productIds.joinToString(",") { "?" }
        val rows =
            jdbcTemplate.queryForList(
                "SELECT units, avg_cost_basis, total_cost_basis, currency " +
                    "FROM portfolio_holdings WHERE product_id IN ($ph)",
                *productIds.toTypedArray(),
            )
        assertThat(rows).hasSize(INVESTOR_COUNT * productIds.size)
        rows.forEach { row ->
            val units = row["units"] as BigDecimal
            val avgCost = row["avg_cost_basis"] as BigDecimal
            val totalCost = row["total_cost_basis"] as BigDecimal
            val currency = row["currency"] as String
            assertThat(units).isGreaterThanOrEqualTo(BigDecimal.ZERO)
            assertThat(totalCost).isGreaterThanOrEqualTo(BigDecimal.ZERO)
            assertThat(currency).matches("^[A-Z]{3}$")
            val consistent =
                units.compareTo(BigDecimal.ZERO) > 0 ||
                    (avgCost.compareTo(BigDecimal.ZERO) == 0 && totalCost.compareTo(BigDecimal.ZERO) == 0)
            assertThat(consistent)
                .withFailMessage("Zero-unit invariant violated: u=%s avg=%s tot=%s", units, avgCost, totalCost)
                .isTrue()
        }
    }

    private fun assertLedgerBalanced() {
        val report = reconcileLedgerUseCase.reconcile()
        assertThat(report.balanced)
            .withFailMessage(
                "Ledger imbalanced: tx=%s acct=%s",
                report.transactionImbalances,
                report.accountDiscrepancies,
            ).isTrue()
        assertThat(report.unbalancedTransactionsCount).isEqualTo(0)
        assertThat(report.accountDiscrepanciesCount).isEqualTo(0)
    }

    private fun assertMetricDeltas(
        before: MetricsSnapshot,
        results: List<OpOutcome>,
    ) {
        val after = captureMetrics()
        val expected = INVESTOR_COUNT.toDouble()
        assertThat(after.buyFeeSuccess - before.buyFeeSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.buyZeroSuccess - before.buyZeroSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.sellFeeSuccess - before.sellFeeSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.sellZeroSuccess - before.sellZeroSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.ordersFailureTotal - before.ordersFailureTotal).isCloseTo(0.0, within(TOLERANCE))

        assertThat(after.buyFeeVolume - before.buyFeeVolume)
            .isCloseTo(sumGrossAmount(results, OpKind.BUY_FEE), within(VOLUME_TOLERANCE))
        assertThat(after.buyZeroVolume - before.buyZeroVolume)
            .isCloseTo(sumGrossAmount(results, OpKind.BUY_ZERO), within(VOLUME_TOLERANCE))
        assertThat(after.sellFeeVolume - before.sellFeeVolume)
            .isCloseTo(sumGrossAmount(results, OpKind.SELL_FEE), within(VOLUME_TOLERANCE))
        assertThat(after.sellZeroVolume - before.sellZeroVolume)
            .isCloseTo(sumGrossAmount(results, OpKind.SELL_ZERO), within(VOLUME_TOLERANCE))

        assertThat(after.depositsSuccess - before.depositsSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.withdrawalsSuccess - before.withdrawalsSuccess).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.idempotencyReplaysBuy - before.idempotencyReplaysBuy).isCloseTo(expected, within(TOLERANCE))
        assertThat(after.reconciliationFailures - before.reconciliationFailures).isCloseTo(0.0, within(TOLERANCE))
    }

    private fun sumGrossAmount(
        results: List<OpOutcome>,
        kind: OpKind,
    ): Double =
        results
            .filter {
                it.kind == kind &&
                    it.result.status == HttpStatus.CREATED &&
                    it.result.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED) != "true"
            }.map {
                BigDecimal(textAt(objectMapper.readTree(it.result.body), "data", "grossAmount"))
            }.fold(BigDecimal.ZERO, BigDecimal::add)
            .toDouble()

    private fun createConstraintProbeFixture(): ProbeFixture {
        val adminToken = seedAdminAndLogin("stress-probe-admin-${UuidV7.next()}@spiko.fin")
        val product = createProduct(adminToken, uniqueCode("PRB"), ProductType.BOND, "100.00000000", 10)
        val (userId, _, _) = registerInvestor("stress-probe-inv-${UuidV7.next()}@spiko.fin")
        return ProbeFixture(userId, product.id)
    }

    private fun captureMetrics(): MetricsSnapshot =
        MetricsSnapshot(
            buyFeeSuccess = orderCount("BUY", "MONEY_MARKET"),
            buyZeroSuccess = orderCount("BUY", "GOLD"),
            sellFeeSuccess = orderCount("SELL", "MONEY_MARKET"),
            sellZeroSuccess = orderCount("SELL", "GOLD"),
            ordersFailureTotal =
                meterRegistry
                    .find(FintechMetrics.METRIC_ORDERS_TOTAL)
                    .tags("outcome", "failure")
                    .counters()
                    .sumOf { it.count() },
            buyFeeVolume = orderVolume("BUY", "MONEY_MARKET"),
            buyZeroVolume = orderVolume("BUY", "GOLD"),
            sellFeeVolume = orderVolume("SELL", "MONEY_MARKET"),
            sellZeroVolume = orderVolume("SELL", "GOLD"),
            depositsSuccess = counter(FintechMetrics.METRIC_DEPOSITS_TOTAL, "outcome", "success"),
            withdrawalsSuccess = counter(FintechMetrics.METRIC_WITHDRAWALS_TOTAL, "outcome", "success"),
            idempotencyReplaysBuy = counter(FintechMetrics.METRIC_IDEMPOTENCY_REPLAYS, "operation", "order_buy"),
            reconciliationFailures = counter(FintechMetrics.METRIC_RECONCILIATION_FAILURES),
        )

    private fun orderCount(
        side: String,
        type: String,
    ): Double = counter(FintechMetrics.METRIC_ORDERS_TOTAL, "side", side, "product_type", type, "outcome", "success")

    private fun orderVolume(
        side: String,
        type: String,
    ): Double = counter(FintechMetrics.METRIC_ORDER_VOLUME_USD, "side", side, "product_type", type)

    private fun counter(
        name: String,
        vararg tags: String,
    ): Double =
        meterRegistry
            .find(name)
            .tags(*tags)
            .counter()
            ?.count() ?: 0.0

    private fun queryDeadlockCount(): Long =
        jdbcTemplate.queryForObject(
            "SELECT COALESCE(deadlocks, 0) FROM pg_stat_database WHERE datname = current_database()",
            Long::class.java,
        ) ?: 0L

    private fun <T> runTasksConcurrently(tasks: List<() -> T>): List<T> {
        val executor = Executors.newFixedThreadPool(tasks.size)
        val readyLatch = CountDownLatch(tasks.size)
        val startLatch = CountDownLatch(1)
        return try {
            val futures =
                tasks.map { task ->
                    executor.submit(
                        Callable {
                            readyLatch.countDown()
                            check(startLatch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                                "Timed out waiting for concurrent storm start gate"
                            }
                            task()
                        },
                    )
                }
            check(readyLatch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Timed out waiting for storm worker threads to become ready"
            }
            startLatch.countDown()
            futures.map { it.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun createProduct(
        adminToken: String,
        code: String,
        type: ProductType,
        nav: String,
        feeBps: Int,
    ): ProductRef {
        val body =
            mapOf(
                "code" to code,
                "name" to "Stress Test $code",
                "productType" to type.name,
                "currency" to "USD",
                "currentNav" to nav,
                "minInvestmentAmount" to "10.0000",
                "feeBps" to feeBps,
            )
        val res = postJson("/api/v1/admin/products", body, adminToken)
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(res.body).path("data")
        return ProductRef(UUID.fromString(data.path("id").asString()), data.path("code").asString())
    }

    private fun registerInvestor(email: String): Triple<UUID, UUID, String> {
        val body = mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Stress Investor")
        val res = postJson("/api/v1/auth/register", body)
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(res.body).path("data")
        return Triple(
            UUID.fromString(data.path("user").path("id").asString()),
            UUID.fromString(data.path("cashAccountId").asString()),
            data.path("tokens").path("accessToken").asString(),
        )
    }

    private fun seedAdminAndLogin(email: String): String {
        val encoded = checkNotNull(passwordEncoder.encode(DEFAULT_PASSWORD))
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, full_name, role, status) " +
                    "VALUES (?, ?, ?, ?, 'ADMIN', 'ACTIVE')",
                UuidV7.next(),
                email.lowercase(),
                encoded,
                "Stress Admin",
            )
        }
        val res = postJson("/api/v1/auth/login", mapOf("email" to email, "password" to DEFAULT_PASSWORD))
        assertThat(res.status).isEqualTo(HttpStatus.OK)
        return textAt(objectMapper.readTree(res.body), "data", "tokens", "accessToken")
    }

    private fun postDeposit(
        token: String,
        amount: String,
        key: String,
    ) = postJson("/api/v1/accounts/deposit", mapOf("amount" to amount, "currency" to "USD"), token, key)

    private fun postWithdraw(
        token: String,
        amount: String,
        key: String,
    ) = postJson("/api/v1/accounts/withdraw", mapOf("amount" to amount, "currency" to "USD"), token, key)

    private fun postBuy(
        token: String,
        productId: UUID,
        amount: String,
        key: String,
    ) = postJson(
        "/api/v1/orders/buy",
        mapOf("productId" to productId.toString(), "amount" to amount, "currency" to "USD"),
        token,
        key,
    )

    private fun postSell(
        token: String,
        productId: UUID,
        units: String,
        key: String,
    ) = postJson("/api/v1/orders/sell", mapOf("productId" to productId.toString(), "units" to units), token, key)

    private fun patchNav(
        adminToken: String,
        productId: UUID,
        newNav: String,
        expectedVersion: Long,
    ) = apiClient()
        .patch()
        .uri("/api/v1/admin/products/$productId/price")
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.AUTHORIZATION, "Bearer $adminToken")
        .body(objectMapper.writeValueAsString(mapOf("navPrice" to newNav, "expectedVersion" to expectedVersion)))
        .exchange { _, res ->
            HttpResult(HttpStatus.valueOf(res.statusCode.value()), res.headers, res.bodyTo(String::class.java) ?: "")
        }

    private fun get(
        path: String,
        bearerToken: String,
    ) = apiClient()
        .get()
        .uri(path)
        .header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
        .exchange { _, res ->
            HttpResult(HttpStatus.valueOf(res.statusCode.value()), res.headers, res.bodyTo(String::class.java) ?: "")
        }

    private fun postJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
        idempotencyKey: String? = null,
    ) = apiClient()
        .post()
        .uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .apply {
            if (bearerToken != null) header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
            if (idempotencyKey != null) header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
        }.body(objectMapper.writeValueAsString(payload))
        .exchange { _, res ->
            HttpResult(HttpStatus.valueOf(res.statusCode.value()), res.headers, res.bodyTo(String::class.java) ?: "")
        }

    private fun deleteRedisKeys(pattern: String) {
        val keys = stringRedisTemplate.keys(pattern)
        if (!keys.isNullOrEmpty()) stringRedisTemplate.delete(keys)
    }

    private fun uniqueCode(tag: String): String = "IT-STRESS-$tag-${UuidV7.next().toString().take(8)}".uppercase()

    private fun textAt(
        root: JsonNode,
        vararg segments: String,
    ): String = segments.fold(root) { node, seg -> node.path(seg) }.asString()

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
        private const val INVESTOR_COUNT = 4
        private const val EXPECTED_TOTAL_OPS = 40
        private const val LATCH_TIMEOUT_SECONDS = 10L
        private const val FUTURE_TIMEOUT_SECONDS = 45L
        private const val TOLERANCE = 0.0001
        private const val VOLUME_TOLERANCE = 0.001
    }
}

private class V7ConstraintProbe(
    private val jdbcTemplate: JdbcTemplate,
    private val transactionTemplate: TransactionTemplate,
) {
    fun verifyAll(fixture: ProbeFixture) {
        listOf(
            "chk_investment_orders_status" to OrderProbe(status = "PENDING"),
            "chk_investment_orders_net_amount" to OrderProbe(side = "BUY", net = "100.0000", status = "REJECTED"),
            "chk_investment_orders_net_amount" to OrderProbe(side = "SELL", net = "101.0000", status = "REJECTED"),
            "chk_investment_orders_executed_ledger_tx" to OrderProbe(status = "EXECUTED"),
            "chk_investment_orders_currency" to OrderProbe(currency = "usd", status = "REJECTED"),
            "chk_investment_orders_currency" to OrderProbe(currency = "US", status = "REJECTED"),
        ).forEach { (constraint, probe) ->
            assertRejected(constraint) { insertOrder(fixture, probe) }
        }
        listOf("usd", "US").forEach { badCurrency ->
            assertRejected("chk_portfolio_holdings_currency") {
                insertHolding(fixture, badCurrency, "1.00000000", "100.00000000", "100.0000")
            }
        }
        assertRejected("chk_portfolio_holdings_zero_unit_consistency") {
            insertHolding(fixture, "USD", "0.00000000", "10.00000000", "0.0000")
        }
        assertRejected("chk_portfolio_holdings_zero_unit_consistency") {
            insertHolding(fixture, "USD", "0.00000000", "0.00000000", "10.0000")
        }
        val indexDef =
            jdbcTemplate.queryForObject(
                "SELECT indexdef FROM pg_indexes " +
                    "WHERE tablename = 'investment_orders' AND indexname = 'idx_investment_orders_ledger_tx_id'",
                String::class.java,
            )
        assertThat(indexDef).isNotNull().contains("WHERE (ledger_tx_id IS NOT NULL)")
        // Verify TRUNCATE is blocked by V8 triggers on both child and parent (including CASCADE across FK dependents).
        assertTruncateBlocked("ledger_entries")
        assertTruncateBlocked("ledger_transactions CASCADE")
    }

    private fun assertTruncateBlocked(tableName: String) {
        var caught: DataAccessException? = null
        transactionTemplate.executeWithoutResult { status ->
            status.setRollbackOnly()
            try {
                jdbcTemplate.execute("TRUNCATE TABLE $tableName")
            } catch (ex: DataAccessException) {
                caught = ex
            }
        }
        assertThat(caught)
            .withFailMessage("Expected TRUNCATE on '%s' to be blocked by V8 trigger", tableName)
            .isNotNull()
        assertThat(caught?.rootCause?.message ?: "")
            .contains("prevent_ledger_mutation")
            .contains("append-only")
            .contains("TRUNCATE")
    }

    private fun assertRejected(
        expectedConstraint: String,
        action: () -> Unit,
    ) {
        var caught: DataIntegrityViolationException? = null
        transactionTemplate.executeWithoutResult { status ->
            status.setRollbackOnly()
            try {
                action()
            } catch (ex: DataIntegrityViolationException) {
                caught = ex
            }
        }
        assertThat(caught).withFailMessage("Expected constraint '%s' rejection", expectedConstraint).isNotNull()
        assertThat(caught?.mostSpecificCause?.message ?: "").contains(expectedConstraint)
    }

    private fun insertOrder(
        fixture: ProbeFixture,
        probe: OrderProbe,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO investment_orders (
                id, user_id, product_id, side, units, executed_nav,
                gross_amount, fee_amount, net_amount, currency, status, ledger_tx_id
            ) VALUES (?, ?, ?, ?, 1.00000000, 100.00000000, ?, ?, ?, ?, ?, NULL)
            """.trimIndent(),
            UuidV7.next(),
            fixture.userId,
            fixture.productId,
            probe.side,
            BigDecimal(probe.gross),
            BigDecimal(probe.fee),
            BigDecimal(probe.net),
            probe.currency,
            probe.status,
        )
    }

    private fun insertHolding(
        fixture: ProbeFixture,
        currency: String,
        units: String,
        avgCost: String,
        totalCost: String,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO portfolio_holdings (
                id, user_id, product_id, currency, units, avg_cost_basis, total_cost_basis, realized_pnl, version
            ) VALUES (?, ?, ?, ?, ?, ?, ?, 0.0000, 0)
            """.trimIndent(),
            UuidV7.next(),
            fixture.userId,
            fixture.productId,
            currency,
            BigDecimal(units),
            BigDecimal(avgCost),
            BigDecimal(totalCost),
        )
    }
}

private enum class OpKind {
    DEPOSIT,
    WITHDRAW,
    BUY_FEE,
    BUY_ZERO,
    SELL_FEE,
    SELL_ZERO,
    REPLAY_BUY,
    READ_PORTFOLIO,
    READ_LEDGER,
    NAV_FEE,
    NAV_ZERO,
}

private data class OpOutcome(
    val kind: OpKind,
    val result: HttpResult,
)

private data class HttpResult(
    val status: HttpStatus,
    val headers: HttpHeaders,
    val body: String,
)

private data class ProductRef(
    val id: UUID,
    val code: String,
)

private data class InvestorFixture(
    val index: Int,
    val userId: UUID,
    val cashAccountId: UUID,
    val token: String,
    val replayBuyKey: String,
)

private data class ProbeFixture(
    val userId: UUID,
    val productId: UUID,
)

private data class OrderProbe(
    val side: String = "BUY",
    val gross: String = "100.0000",
    val fee: String = "1.0000",
    val net: String = "101.0000",
    val currency: String = "USD",
    val status: String = "EXECUTED",
)

private data class MetricsSnapshot(
    val buyFeeSuccess: Double,
    val buyZeroSuccess: Double,
    val sellFeeSuccess: Double,
    val sellZeroSuccess: Double,
    val ordersFailureTotal: Double,
    val buyFeeVolume: Double,
    val buyZeroVolume: Double,
    val sellFeeVolume: Double,
    val sellZeroVolume: Double,
    val depositsSuccess: Double,
    val withdrawalsSuccess: Double,
    val idempotencyReplaysBuy: Double,
    val reconciliationFailures: Double,
)
