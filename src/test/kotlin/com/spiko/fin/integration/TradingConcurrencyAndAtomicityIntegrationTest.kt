package com.spiko.fin.integration

import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.DepositUseCase
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.`in`.RegisterUseCase
import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.order.application.port.`in`.BuyOrderCommand
import com.spiko.fin.order.application.port.`in`.BuyProductUseCase
import com.spiko.fin.order.application.port.`in`.SellOrderCommand
import com.spiko.fin.order.application.port.`in`.SellProductUseCase
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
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
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@DisplayName("Phase 7 Trading Concurrency, First-Buy Race & Atomicity Rollback Integration Tests")
class TradingConcurrencyAndAtomicityIntegrationTest : BaseIntegrationTest() {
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
    private lateinit var registerUseCase: RegisterUseCase

    @Autowired
    private lateinit var depositUseCase: DepositUseCase

    @Autowired
    private lateinit var buyProductUseCase: BuyProductUseCase

    @Autowired
    private lateinit var sellProductUseCase: SellProductUseCase

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @Autowired
    private lateinit var getProductUseCase: GetProductUseCase

    @BeforeEach
    fun resetRateLimitBuckets() {
        val keys = stringRedisTemplate.keys("spiko:ratelimit:*")
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
    }

    @AfterEach
    fun cleanupTestProducts() {
        transactionTemplate.executeWithoutResult {
            val testIds =
                jdbcTemplate.queryForList(
                    "SELECT id FROM investment_products WHERE code LIKE 'IT-TCR-%'",
                    UUID::class.java,
                )
            if (testIds.isNotEmpty()) {
                val placeholders = testIds.joinToString(",") { "?" }
                val args = testIds.toTypedArray()
                val orderIds =
                    jdbcTemplate.queryForList(
                        "SELECT id FROM investment_orders WHERE product_id IN ($placeholders)",
                        UUID::class.java,
                        *args,
                    )
                if (orderIds.isNotEmpty()) {
                    val orderPlaceholders = orderIds.joinToString(",") { "?" }
                    jdbcTemplate.update(
                        "DELETE FROM outbox_events WHERE aggregate_id IN ($orderPlaceholders)",
                        *orderIds.toTypedArray(),
                    )
                }
                jdbcTemplate.update("DELETE FROM investment_orders WHERE product_id IN ($placeholders)", *args)
                jdbcTemplate.update("DELETE FROM portfolio_holdings WHERE product_id IN ($placeholders)", *args)
                jdbcTemplate.update("DELETE FROM product_price_history WHERE product_id IN ($placeholders)", *args)
                jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN ($placeholders)", *args)
                jdbcTemplate.update("DELETE FROM investment_products WHERE id IN ($placeholders)", *args)
            }
        }
        val cacheKeys = stringRedisTemplate.keys("spiko:cache:product-*")
        if (!cacheKeys.isNullOrEmpty()) {
            stringRedisTemplate.delete(cacheKeys)
        }
    }

    @Test
    fun `10 concurrent BUY orders race cleanly on cash and first-time holding creation`() {
        val adminToken = seedAdminAndLogin("tcr-admin-buy-${UuidV7.next()}@spiko.fin")
        val productId = createProduct(adminToken, uniqueCode("BUY"), ProductType.MONEY_MARKET, "100.00000000", 0)
        val (accountId, investorToken) = registerInvestorWallet("tcr-inv-buy-${UuidV7.next()}@spiko.fin")
        depositViaApi(investorToken, "500.00")

        val seq = AtomicInteger(0)
        val responses =
            runConcurrently(CONCURRENT_THREADS) {
                val n = seq.incrementAndGet()
                postJson(
                    "/api/v1/orders/buy",
                    mapOf("productId" to productId.toString(), "amount" to "100.00", "currency" to "USD"),
                    investorToken,
                    "tcr-buy-$n-${UuidV7.next()}",
                )
            }

        val successes = responses.filter { it.first == HttpStatus.CREATED }
        val failures = responses.filter { it.first != HttpStatus.CREATED }
        assertThat(successes).hasSize(EXPECTED_BUY_SUCCESS)
        assertThat(failures).hasSize(CONCURRENT_THREADS - EXPECTED_BUY_SUCCESS)
        failures.forEach { (status, body) ->
            assertThat(status).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(
                objectMapper
                    .readTree(body)
                    .path("error")
                    .path("code")
                    .asString(),
            ).isEqualTo("INSUFFICIENT_FUNDS")
        }

        assertThat(queryBalance(accountId)).isEqualByComparingTo(BigDecimal("0.0000"))
        val holdingData = objectMapper.readTree(get("/api/v1/portfolio/holdings/$productId", investorToken).second)
        assertThat(holdingData.path("data").path("units").asString()).isEqualTo("5.00000000")
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    @Test
    fun `10 concurrent SELL orders race cleanly on limited holding units with zero negative units`() {
        val adminToken = seedAdminAndLogin("tcr-admin-sell-${UuidV7.next()}@spiko.fin")
        val productId = createProduct(adminToken, uniqueCode("SEL"), ProductType.GOLD, "100.00000000", 0)
        val (_, investorToken) = registerInvestorWallet("tcr-inv-sell-${UuidV7.next()}@spiko.fin")
        depositViaApi(investorToken, "500.00")

        val initialBuy =
            postJson(
                "/api/v1/orders/buy",
                mapOf("productId" to productId.toString(), "amount" to "500.00", "currency" to "USD"),
                investorToken,
                "tcr-seed-buy-${UuidV7.next()}",
            )
        assertThat(initialBuy.first).isEqualTo(HttpStatus.CREATED)

        val seq = AtomicInteger(0)
        val responses =
            runConcurrently(CONCURRENT_THREADS) {
                val n = seq.incrementAndGet()
                postJson(
                    "/api/v1/orders/sell",
                    mapOf("productId" to productId.toString(), "units" to "1.00000000"),
                    investorToken,
                    "tcr-sell-$n-${UuidV7.next()}",
                )
            }

        val successes = responses.filter { it.first == HttpStatus.CREATED }
        val failures = responses.filter { it.first != HttpStatus.CREATED }
        assertThat(successes).hasSize(EXPECTED_SELL_SUCCESS)
        assertThat(failures).hasSize(CONCURRENT_THREADS - EXPECTED_SELL_SUCCESS)
        failures.forEach { (status, body) ->
            assertThat(status).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
            assertThat(
                objectMapper
                    .readTree(body)
                    .path("error")
                    .path("code")
                    .asString(),
            ).isEqualTo("INSUFFICIENT_HOLDINGS")
        }

        val holdingData = objectMapper.readTree(get("/api/v1/portfolio/holdings/$productId", investorToken).second)
        assertThat(holdingData.path("data").path("units").asString()).isEqualTo("0.00000000")
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    @Test
    fun `getAuthoritativeProductForShare refreshes L1-cached product after concurrent NAV and status update`() {
        val adminToken = seedAdminAndLogin("tcr-admin-l1-${UuidV7.next()}@spiko.fin")
        val productUuid = createProduct(adminToken, uniqueCode("L1R"), ProductType.BOND, "100.00000000", 10)
        val productId = ProductId(productUuid)
        val requiresNew =
            TransactionTemplate(checkNotNull(transactionTemplate.transactionManager)).apply {
                propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
            }

        transactionTemplate.executeWithoutResult {
            // Simulate OrderExecutionService pre-loading the product into Hibernate's L1 cache before locking.
            val initial = checkNotNull(getProductUseCase.getProductsByIds(listOf(productId))[productId])
            assertThat(initial.currentNav).isEqualByComparingTo("100.00000000")
            assertThat(initial.status).isEqualTo(ProductStatus.ACTIVE)

            // Commit a concurrent admin NAV + status update on a separate PostgreSQL transaction.
            requiresNew.executeWithoutResult {
                jdbcTemplate.update(
                    "UPDATE investment_products SET current_nav = ?, fee_bps = ?, status = ?, version = version + 1 " +
                        "WHERE id = ?",
                    BigDecimal("125.00000000"),
                    25,
                    ProductStatus.SUSPENDED.name,
                    productUuid,
                )
            }

            // FOR SHARE must return the freshly committed row, never the stale L1-cached entity.
            val locked = getProductUseCase.getAuthoritativeProductForShare(productId)
            assertThat(locked.currentNav).isEqualByComparingTo("125.00000000")
            assertThat(locked.feeBps).isEqualTo(25)
            assertThat(locked.status).isEqualTo(ProductStatus.SUSPENDED)
        }
    }

    @Test
    fun `simulated mid-transaction crash rolls back BUY and SELL across all 7 tables atomically`() {
        val adminToken = seedAdminAndLogin("tcr-admin-atom-${UuidV7.next()}@spiko.fin")
        val productUuid = createProduct(adminToken, uniqueCode("ATM"), ProductType.MONEY_MARKET, "100.25000000", 10)
        val registered =
            registerUseCase.register(
                RegisterCommand("tcr-atom-${UuidV7.next()}@spiko.fin", DEFAULT_PASSWORD, "Atomicity Trader"),
            )
        val userId = registered.user.id
        val accountId = registered.cashAccountId.value
        val productId = ProductId(productUuid)

        depositUseCase.deposit(DepositCommand(userId, BigDecimal("1000.00"), "USD", "tcr-dep-${UuidV7.next()}", "Seed"))

        val buyKey = "tcr-crash-buy-${UuidV7.next()}"
        val beforeBuy = snapshot(userId.value, accountId, buyKey)

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                buyProductUseCase.buy(BuyOrderCommand(userId, productId, BigDecimal("200.00"), "USD", buyKey))
                error("Simulated mid-tx BUY crash")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        assertSnapshotUnchanged(beforeBuy, userId.value, accountId, buyKey)

        // Retry with the exact same Idempotency-Key succeeds cleanly
        val committedBuy =
            buyProductUseCase.buy(BuyOrderCommand(userId, productId, BigDecimal("200.00"), "USD", buyKey))
        assertThat(committedBuy.replayed).isFalse()

        val sellKey = "tcr-crash-sell-${UuidV7.next()}"
        val beforeSell = snapshot(userId.value, accountId, sellKey)

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                sellProductUseCase.sell(SellOrderCommand(userId, productId, BigDecimal("1.00000000"), sellKey))
                error("Simulated mid-tx SELL crash")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        assertSnapshotUnchanged(beforeSell, userId.value, accountId, sellKey)
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    private fun snapshot(
        userId: UUID,
        accountId: UUID,
        idemKey: String,
    ): TableSnapshot =
        TableSnapshot(
            cashBalance = queryBalance(accountId),
            holdingCount = count("SELECT COUNT(*) FROM portfolio_holdings WHERE user_id = ?", userId),
            orderCount = count("SELECT COUNT(*) FROM investment_orders WHERE user_id = ?", userId),
            ledgerTxCount = count("SELECT COUNT(*) FROM ledger_transactions"),
            ledgerEntryCount = count("SELECT COUNT(*) FROM ledger_entries"),
            idempotencyCount =
                count(
                    "SELECT COUNT(*) FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                    userId,
                    idemKey,
                ),
            outboxCount = count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'INVESTMENT_ORDER'"),
        )

    private fun assertSnapshotUnchanged(
        before: TableSnapshot,
        userId: UUID,
        accountId: UUID,
        idemKey: String,
    ) {
        assertThat(queryBalance(accountId)).isEqualByComparingTo(before.cashBalance)
        assertThat(count("SELECT COUNT(*) FROM portfolio_holdings WHERE user_id = ?", userId))
            .isEqualTo(before.holdingCount)
        assertThat(count("SELECT COUNT(*) FROM investment_orders WHERE user_id = ?", userId))
            .isEqualTo(before.orderCount)
        assertThat(count("SELECT COUNT(*) FROM ledger_transactions")).isEqualTo(before.ledgerTxCount)
        assertThat(count("SELECT COUNT(*) FROM ledger_entries")).isEqualTo(before.ledgerEntryCount)
        assertThat(
            count(
                "SELECT COUNT(*) FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                userId,
                idemKey,
            ),
        ).isEqualTo(before.idempotencyCount)
        assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'INVESTMENT_ORDER'"))
            .isEqualTo(before.outboxCount)
    }

    private fun queryBalance(accountId: UUID): BigDecimal =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT balance FROM cash_accounts WHERE id = ?",
                BigDecimal::class.java,
                accountId,
            ),
        )

    private fun count(
        sql: String,
        vararg args: Any,
    ): Int = checkNotNull(jdbcTemplate.queryForObject(sql, Int::class.java, *args))

    private fun createProduct(
        adminToken: String,
        code: String,
        type: ProductType,
        nav: String,
        feeBps: Int,
    ): UUID {
        val (status, body) =
            postJson(
                "/api/v1/admin/products",
                mapOf(
                    "code" to code,
                    "name" to "Race Test $code",
                    "productType" to type.name,
                    "currency" to "USD",
                    "currentNav" to nav,
                    "minInvestmentAmount" to "10.0000",
                    "feeBps" to feeBps,
                ),
                adminToken,
            )
        assertThat(status).isEqualTo(HttpStatus.CREATED)
        return UUID.fromString(
            objectMapper
                .readTree(body)
                .path("data")
                .path("id")
                .asString(),
        )
    }

    private fun registerInvestorWallet(email: String): Pair<UUID, String> {
        val (status, body) =
            postJson(
                "/api/v1/auth/register",
                mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Race Trader"),
            )
        assertThat(status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(body).path("data")
        return UUID.fromString(data.path("cashAccountId").asString()) to
            data.path("tokens").path("accessToken").asString()
    }

    private fun depositViaApi(
        token: String,
        amount: String,
    ) {
        val (status, _) =
            postJson(
                "/api/v1/accounts/deposit",
                mapOf("amount" to amount, "currency" to "USD"),
                token,
                "tcr-dep-${UuidV7.next()}",
            )
        assertThat(status).isEqualTo(HttpStatus.OK)
    }

    private fun seedAdminAndLogin(email: String): String {
        val encoded = checkNotNull(passwordEncoder.encode(DEFAULT_PASSWORD))
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role, status)
                VALUES (?, ?, ?, ?, 'ADMIN', 'ACTIVE')
                """.trimIndent(),
                UuidV7.next(),
                email.lowercase(),
                encoded,
                "Seeded Admin",
            )
        }
        val (status, body) = postJson("/api/v1/auth/login", mapOf("email" to email, "password" to DEFAULT_PASSWORD))
        assertThat(status).isEqualTo(HttpStatus.OK)
        return objectMapper
            .readTree(body)
            .path("data")
            .path("tokens")
            .path("accessToken")
            .asString()
    }

    private fun get(
        path: String,
        bearerToken: String,
    ): Pair<HttpStatus, String> =
        apiClient()
            .get()
            .uri(path)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
            .exchange { _, res ->
                HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "")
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

    private fun uniqueCode(tag: String): String = "IT-TCR-$tag-${UuidV7.next().toString().take(8)}".uppercase()

    private data class TableSnapshot(
        val cashBalance: BigDecimal,
        val holdingCount: Int,
        val orderCount: Int,
        val ledgerTxCount: Int,
        val ledgerEntryCount: Int,
        val idempotencyCount: Int,
        val outboxCount: Int,
    )

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
        private const val CONCURRENT_THREADS = 10
        private const val EXPECTED_BUY_SUCCESS = 5
        private const val EXPECTED_SELL_SUCCESS = 5
    }
}
