package com.spiko.fin.integration

import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.idempotency.IdempotencyService
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@DisplayName("Phase 7 End-to-End Trading Engine & Portfolio Analytics Integration Tests")
class TradingAndPortfolioIntegrationTest : BaseIntegrationTest() {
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

    @BeforeEach
    fun resetRedisState() {
        deleteRedisKeys("spiko:ratelimit:*")
        deleteRedisKeys("spiko:cache:product-*")
    }

    @AfterEach
    fun cleanupTestProducts() {
        transactionTemplate.executeWithoutResult {
            val testIds =
                jdbcTemplate.queryForList(
                    "SELECT id FROM investment_products WHERE code LIKE 'IT-TP-%'",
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
        deleteRedisKeys("spiko:cache:product-*")
    }

    @Test
    fun `full lifecycle deposit, buy, idempotency, NAV increase, portfolio, partial and full sell, reconcile`() {
        val adminToken = seedUserAndLogin("tp-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val investorToken = registerInvestor("tp-inv-${UuidV7.next()}@spiko.fin")
        val mmf =
            createProduct(
                adminToken,
                ProductSpec(uniqueCode("MMF"), ProductType.MONEY_MARKET, "100.00000000", "10.0000", 10),
            )
        val gold =
            createProduct(
                adminToken,
                ProductSpec(uniqueCode("GLD"), ProductType.GOLD, "50.00000000", "25.0000", 20),
            )

        deposit(investorToken, "2000.00")
        val mmfOrderId = assertMmfBuyAndIdempotency(investorToken, mmf.id)

        val goldBuyRes = postBuy(investorToken, gold.id, "500.00", "tp-gold-buy-${UuidV7.next()}")
        assertThat(goldBuyRes.status).isEqualTo(HttpStatus.CREATED)
        assertOrderHistory(investorToken, mmfOrderId)

        updateNav(adminToken, mmf.id, "120.00000000", expectedVersion = 0)
        updateNav(adminToken, gold.id, "60.00000000", expectedVersion = 0)
        assertPortfolioAfterNavIncrease(investorToken)

        assertPartialAndFullSell(investorToken, mmf.id, gold.code)
        assertWithdrawAndReconcile(investorToken, adminToken)
    }

    @Test
    fun `zero-fee product posts 2-leg ledger and guards reject suspended, below-min, insufficient, and BOLA calls`() {
        val adminToken = seedUserAndLogin("tp-guard-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val auditorToken = seedUserAndLogin("tp-guard-aud-${UuidV7.next()}@spiko.fin", "AUDITOR")
        val investorA = registerInvestor("tp-guard-a-${UuidV7.next()}@spiko.fin")
        val investorB = registerInvestor("tp-guard-b-${UuidV7.next()}@spiko.fin")

        val zeroFeeProd =
            createProduct(adminToken, ProductSpec(uniqueCode("ZFE"), ProductType.BOND, "100.00000000", "50.0000", 0))
        deposit(investorA, "100.00")

        val buyRes = postBuy(investorA, zeroFeeProd.id, "50.00", "tp-zfee-buy-${UuidV7.next()}")
        assertThat(buyRes.status).isEqualTo(HttpStatus.CREATED)
        val buyData = objectMapper.readTree(buyRes.body).path("data")
        val orderId = buyData.path("orderId").asString()
        assertThat(buyData.path("feeAmount").asString()).isEqualTo("0.0000")
        assertThat(countLedgerEntries(UUID.fromString(buyData.path("ledgerTransactionId").asString()))).isEqualTo(2)

        assertTradingGuardRejections(adminToken, investorA, zeroFeeProd.id)
        assertBolaAndRbac(investorB, adminToken, auditorToken, zeroFeeProd.id, orderId)

        val reconcileData = objectMapper.readTree(get("/api/v1/admin/ledger/reconcile", adminToken).body).path("data")
        assertThat(reconcileData.path("balanced").asBoolean()).isTrue()
    }

    private fun assertMmfBuyAndIdempotency(
        investorToken: String,
        mmfId: UUID,
    ): UUID {
        val mmfBuyKey = "tp-mmf-buy-${UuidV7.next()}"
        val mmfBuyRes = postBuy(investorToken, mmfId, "500.00", mmfBuyKey)
        assertThat(mmfBuyRes.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(mmfBuyRes.body).path("data")
        val orderId = UUID.fromString(data.path("orderId").asString())
        val ledgerTxId = UUID.fromString(data.path("ledgerTransactionId").asString())
        assertThat(data.path("units").asString()).isEqualTo("5.00000000")
        assertThat(data.path("feeAmount").asString()).isEqualTo("0.5000")
        assertThat(data.path("netAmount").asString()).isEqualTo("500.5000")
        assertThat(countLedgerEntries(ledgerTxId)).isEqualTo(3)

        val replayRes = postBuy(investorToken, mmfId, "500.00", mmfBuyKey)
        assertThat(replayRes.status).isEqualTo(HttpStatus.CREATED)
        assertThat(replayRes.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isEqualTo("true")
        assertThat(textAt(objectMapper.readTree(replayRes.body), "data", "orderId")).isEqualTo(orderId.toString())

        // Omitted currency and explicit "USD" on a USD product share the exact same idempotency hash (H-2)
        val omittedCurrencyReplay =
            postJson(
                "/api/v1/orders/buy",
                mapOf("productId" to mmfId.toString(), "amount" to "500.00"),
                investorToken,
                mmfBuyKey,
            )
        assertThat(omittedCurrencyReplay.status).isEqualTo(HttpStatus.CREATED)
        assertThat(omittedCurrencyReplay.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED))
            .isEqualTo("true")
        assertThat(textAt(objectMapper.readTree(omittedCurrencyReplay.body), "data", "orderId"))
            .isEqualTo(orderId.toString())

        val conflictRes = postBuy(investorToken, mmfId, "600.00", mmfBuyKey)
        assertErrorCode(conflictRes, HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_CONFLICT")
        return orderId
    }

    private fun assertOrderHistory(
        investorToken: String,
        orderId: UUID,
    ) {
        // Verify unfiltered query (side=null, productId=null), side filter, and productId filter on Postgres (M-3)
        val allOrdersRes = get("/api/v1/orders", investorToken)
        assertThat(allOrdersRes.status).isEqualTo(HttpStatus.OK)
        assertThat(totalElements(allOrdersRes)).isEqualTo(2L)

        val ordersRes = get("/api/v1/orders?side=BUY&page=0&size=10", investorToken)
        assertThat(ordersRes.status).isEqualTo(HttpStatus.OK)
        assertThat(totalElements(ordersRes)).isEqualTo(2L)

        val byIdRes = get("/api/v1/orders/$orderId", investorToken)
        assertThat(byIdRes.status).isEqualTo(HttpStatus.OK)
        val productId = textAt(objectMapper.readTree(byIdRes.body), "data", "productId")
        val byProductRes = get("/api/v1/orders?productId=$productId", investorToken)
        assertThat(byProductRes.status).isEqualTo(HttpStatus.OK)
        assertThat(totalElements(byProductRes)).isEqualTo(1L)
    }

    private fun totalElements(res: HttpResult): Long =
        objectMapper
            .readTree(res.body)
            .path("data")
            .path("pagination")
            .path("totalElements")
            .asLong()

    private fun assertPortfolioAfterNavIncrease(investorToken: String) {
        val data = objectMapper.readTree(get("/api/v1/portfolio", investorToken).body).path("data")
        assertThat(data.path("cashBalance").asString()).isEqualTo("998.5000")
        assertThat(data.path("totalCostBasis").asString()).isEqualTo("1001.5000")
        assertThat(data.path("totalMarketValue").asString()).isEqualTo("1200.0000")
        assertThat(data.path("totalNetWorth").asString()).isEqualTo("2198.5000")
        assertThat(data.path("totalUnrealizedPnl").asString()).isEqualTo("198.5000")
        assertThat(data.path("holdings").size()).isEqualTo(2)
        val allocations = data.path("allocationByProductType")
        assertThat(allocations.size()).isEqualTo(2)
        assertThat(allocations.get(0).path("allocationPct").asString()).isEqualTo("50.0000")
        assertThat(allocations.get(1).path("allocationPct").asString()).isEqualTo("50.0000")
    }

    private fun assertPartialAndFullSell(
        investorToken: String,
        mmfId: UUID,
        goldCode: String,
    ) {
        assertPartialSellAndIdempotency(investorToken, mmfId)

        val partialHolding =
            objectMapper.readTree(get("/api/v1/portfolio/holdings/$mmfId", investorToken).body).path("data")
        assertThat(partialHolding.path("units").asString()).isEqualTo("3.00000000")
        assertThat(partialHolding.path("avgCostBasis").asString()).isEqualTo("100.10000000")
        assertThat(partialHolding.path("realizedPnl").asString()).isEqualTo("39.5600")

        val fullSellRes = postSell(investorToken, mmfId, "3.00000000", "tp-mmf-fsell-${UuidV7.next()}")
        assertThat(fullSellRes.status).isEqualTo(HttpStatus.CREATED)

        val portfolioAfterFull = objectMapper.readTree(get("/api/v1/portfolio", investorToken).body).path("data")
        assertThat(portfolioAfterFull.path("holdings").size()).isEqualTo(1)
        assertThat(
            portfolioAfterFull
                .path("holdings")
                .get(0)
                .path("productCode")
                .asString(),
        ).isEqualTo(goldCode)
        assertThat(portfolioAfterFull.path("totalRealizedPnl").asString()).isEqualTo("98.9000")

        val closedMmf = objectMapper.readTree(get("/api/v1/portfolio/holdings/$mmfId", investorToken).body).path("data")
        assertThat(closedMmf.path("units").asString()).isEqualTo("0.00000000")
        assertThat(closedMmf.path("totalCostBasis").asString()).isEqualTo("0.0000")
        assertThat(closedMmf.path("realizedPnl").asString()).isEqualTo("98.9000")
    }

    private fun assertPartialSellAndIdempotency(
        investorToken: String,
        mmfId: UUID,
    ) {
        val partialSellKey = "tp-mmf-psell-${UuidV7.next()}"
        val partialSellRes = postSell(investorToken, mmfId, "2.00000000", partialSellKey)
        assertThat(partialSellRes.status).isEqualTo(HttpStatus.CREATED)
        val partialData = objectMapper.readTree(partialSellRes.body).path("data")
        val partialOrderId = UUID.fromString(partialData.path("orderId").asString())
        assertThat(partialData.path("grossAmount").asString()).isEqualTo("240.0000")
        assertThat(partialData.path("feeAmount").asString()).isEqualTo("0.2400")
        assertThat(partialData.path("netAmount").asString()).isEqualTo("239.7600")
        assertThat(partialData.path("realizedPnl").asString()).isEqualTo("39.5600")
        assertThat(countLedgerEntries(UUID.fromString(partialData.path("ledgerTransactionId").asString()))).isEqualTo(3)
        assertThat(countOrderOutbox(partialOrderId, "SellOrderExecuted")).isEqualTo(1)

        val sellReplayRes = postSell(investorToken, mmfId, "2.00000000", partialSellKey)
        assertThat(sellReplayRes.status).isEqualTo(HttpStatus.CREATED)
        assertThat(sellReplayRes.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isEqualTo("true")
        assertErrorCode(
            postSell(investorToken, mmfId, "1.00000000", partialSellKey),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "IDEMPOTENCY_KEY_CONFLICT",
        )
    }

    private fun assertWithdrawAndReconcile(
        investorToken: String,
        adminToken: String,
    ) {
        val withdrawRes =
            postJson(
                "/api/v1/accounts/withdraw",
                mapOf("amount" to "500.00", "currency" to "USD"),
                investorToken,
                "tp-wd-${UuidV7.next()}",
            )
        assertThat(withdrawRes.status).isEqualTo(HttpStatus.OK)
        val reconcileData = objectMapper.readTree(get("/api/v1/admin/ledger/reconcile", adminToken).body).path("data")
        assertThat(reconcileData.path("balanced").asBoolean()).isTrue()
    }

    private fun assertTradingGuardRejections(
        adminToken: String,
        investorToken: String,
        productId: UUID,
    ) {
        assertErrorCode(
            postJson(
                "/api/v1/orders/buy",
                mapOf("productId" to productId.toString(), "amount" to "50.00", "currency" to "EUR"),
                investorToken,
                "tp-curr-${UuidV7.next()}",
            ),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "CURRENCY_MISMATCH",
        )
        assertErrorCode(
            postBuy(investorToken, productId, "10.00", "tp-min-${UuidV7.next()}"),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "BELOW_MINIMUM_AMOUNT",
        )
        assertErrorCode(
            postBuy(investorToken, productId, "500.00", "tp-funds-${UuidV7.next()}"),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "INSUFFICIENT_FUNDS",
        )
        assertErrorCode(
            postSell(investorToken, productId, "10.00000000", "tp-hold-${UuidV7.next()}"),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "INSUFFICIENT_HOLDINGS",
        )
        patchJson(
            "/api/v1/admin/products/$productId/status",
            mapOf("status" to "SUSPENDED", "expectedVersion" to 0),
            adminToken,
        )
        assertErrorCode(
            postBuy(investorToken, productId, "50.00", "tp-susp-${UuidV7.next()}"),
            HttpStatus.UNPROCESSABLE_CONTENT,
            "PRODUCT_NOT_TRADABLE",
        )
    }

    private fun assertBolaAndRbac(
        investorB: String,
        adminToken: String,
        auditorToken: String,
        productId: UUID,
        orderId: String,
    ) {
        assertErrorCode(get("/api/v1/orders/$orderId", investorB), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND")
        assertErrorCode(
            get("/api/v1/portfolio/holdings/$productId", investorB),
            HttpStatus.NOT_FOUND,
            "RESOURCE_NOT_FOUND",
        )
        listOf(adminToken, auditorToken).forEach { token ->
            assertErrorCode(get("/api/v1/orders", token), HttpStatus.FORBIDDEN, "FORBIDDEN")
            assertErrorCode(get("/api/v1/portfolio", token), HttpStatus.FORBIDDEN, "FORBIDDEN")
            assertErrorCode(
                postBuy(token, productId, "50.00", "tp-rbac-${UuidV7.next()}"),
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
            )
        }
    }

    private fun createProduct(
        adminToken: String,
        spec: ProductSpec,
    ): ProductRef {
        val res =
            postJson(
                "/api/v1/admin/products",
                mapOf(
                    "code" to spec.code,
                    "name" to "Trading IT ${spec.code}",
                    "productType" to spec.type.name,
                    "currency" to "USD",
                    "currentNav" to spec.nav,
                    "minInvestmentAmount" to spec.minAmount,
                    "feeBps" to spec.feeBps,
                ),
                adminToken,
            )
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(res.body).path("data")
        return ProductRef(UUID.fromString(data.path("id").asString()), data.path("code").asString())
    }

    private fun updateNav(
        adminToken: String,
        productId: UUID,
        newNav: String,
        expectedVersion: Long,
    ) {
        val res =
            patchJson(
                "/api/v1/admin/products/$productId/price",
                mapOf("navPrice" to newNav, "expectedVersion" to expectedVersion),
                adminToken,
            )
        assertThat(res.status).isEqualTo(HttpStatus.OK)
    }

    private fun deposit(
        token: String,
        amount: String,
    ) {
        val res =
            postJson(
                "/api/v1/accounts/deposit",
                mapOf("amount" to amount, "currency" to "USD"),
                token,
                "tp-dep-${UuidV7.next()}",
            )
        assertThat(res.status).isEqualTo(HttpStatus.OK)
    }

    private fun postBuy(
        token: String,
        productId: UUID,
        amount: String,
        key: String,
    ): HttpResult =
        postJson(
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
    ): HttpResult =
        postJson(
            "/api/v1/orders/sell",
            mapOf("productId" to productId.toString(), "units" to units),
            token,
            key,
        )

    private fun countOrderOutbox(
        orderId: UUID,
        eventType: String,
    ): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM outbox_events
                WHERE aggregate_type = 'INVESTMENT_ORDER' AND aggregate_id = ? AND event_type = ?
                """.trimIndent(),
                Int::class.java,
                orderId,
                eventType,
            ),
        )

    private fun countLedgerEntries(txId: UUID): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?",
                Int::class.java,
                txId,
            ),
        )

    private fun registerInvestor(email: String): String {
        val res =
            postJson(
                "/api/v1/auth/register",
                mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Trading Investor"),
            )
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        return textAt(objectMapper.readTree(res.body), "data", "tokens", "accessToken")
    }

    private fun seedUserAndLogin(
        email: String,
        role: String,
    ): String {
        val encoded = checkNotNull(passwordEncoder.encode(DEFAULT_PASSWORD))
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role, status)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE')
                """.trimIndent(),
                UuidV7.next(),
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

    private fun get(
        path: String,
        bearerToken: String? = null,
    ): HttpResult =
        apiClient()
            .get()
            .uri(path)
            .apply {
                if (bearerToken != null) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
                }
            }.exchange { _, res -> toHttpResult(res) }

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
            .exchange { _, res -> toHttpResult(res) }

    private fun patchJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
    ): HttpResult =
        apiClient()
            .patch()
            .uri(path)
            .contentType(MediaType.APPLICATION_JSON)
            .apply {
                if (bearerToken != null) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
                }
            }.body(objectMapper.writeValueAsString(payload))
            .exchange { _, res -> toHttpResult(res) }

    private fun toHttpResult(
        res: org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse,
    ): HttpResult =
        HttpResult(
            status = HttpStatus.valueOf(res.statusCode.value()),
            headers = res.headers,
            body = res.bodyTo(String::class.java) ?: "",
        )

    private fun deleteRedisKeys(pattern: String) {
        val keys = stringRedisTemplate.keys(pattern)
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
    }

    private fun uniqueCode(tag: String): String = "IT-TP-$tag-${UuidV7.next().toString().take(8)}".uppercase()

    private fun textAt(
        root: JsonNode,
        vararg segments: String,
    ): String = segments.fold(root) { node, seg -> node.path(seg) }.asString()

    private data class HttpResult(
        val status: HttpStatus,
        val headers: HttpHeaders,
        val body: String,
    )

    private data class ProductSpec(
        val code: String,
        val type: ProductType,
        val nav: String,
        val minAmount: String,
        val feeBps: Int,
    )

    private data class ProductRef(
        val id: UUID,
        val code: String,
    )

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
    }
}
