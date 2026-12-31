package com.spiko.fin.integration

import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId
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
import java.math.BigDecimal
import java.util.UUID

@DisplayName("Phase 6 Investment Product Catalog & NAV History Integration Tests")
class ProductCatalogIntegrationTest : BaseIntegrationTest() {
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
    private lateinit var getProductUseCase: GetProductUseCase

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
                    "SELECT id FROM investment_products WHERE code LIKE ?",
                    UUID::class.java,
                    "$TEST_CODE_PREFIX%",
                )
            if (testIds.isNotEmpty()) {
                val placeholders = testIds.joinToString(",") { "?" }
                val args = testIds.toTypedArray()
                jdbcTemplate.update(
                    "DELETE FROM product_price_history WHERE product_id IN ($placeholders)",
                    *args,
                )
                jdbcTemplate.update(
                    "DELETE FROM outbox_events WHERE aggregate_id IN ($placeholders)",
                    *args,
                )
                jdbcTemplate.update(
                    "DELETE FROM investment_products WHERE id IN ($placeholders)",
                    *args,
                )
            }
            jdbcTemplate.update(
                """
                DELETE FROM idempotency_keys
                WHERE user_id IN (SELECT id FROM users WHERE email LIKE ?)
                """.trimIndent(),
                TEST_USER_EMAIL_PATTERN,
            )
        }
        deleteRedisKeys("spiko:cache:product-*")
    }

    @Test
    fun `seeded 5 USD products support listing, type filtering, and pagination`() {
        val investorToken = registerInvestor("prod-list-${UuidV7.next()}@spiko.fin")

        val listRes = get("/api/v1/products", investorToken)
        assertThat(listRes.status).isEqualTo(HttpStatus.OK)
        val listData = objectMapper.readTree(listRes.body).path("data")
        val codes = jsonArrayValues(listData.path("items")).map { it.path("code").asString() }
        assertThat(codes).containsExactlyInAnyOrderElementsOf(SEEDED_CODES_BY_TYPE.values)
        assertThat(listData.path("pagination").path("totalElements").asLong()).isEqualTo(5L)

        SEEDED_CODES_BY_TYPE.forEach { (type, expectedCode) ->
            val filteredRes = get("/api/v1/products?productType=${type.name}", investorToken)
            assertThat(filteredRes.status).isEqualTo(HttpStatus.OK)
            val items = objectMapper.readTree(filteredRes.body).path("data").path("items")
            assertThat(items.size()).isEqualTo(1)
            assertThat(items.get(0).path("code").asString()).isEqualTo(expectedCode)
            assertThat(items.get(0).path("currency").asString()).isEqualTo("USD")
        }

        verifySeededPagination(investorToken)
    }

    @Test
    fun `redis caches item, price history, and catalog list and invalidates after commit on price update`() {
        val adminToken = seedUserAndLogin("prod-cache-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val productId =
            createProductViaApi(
                adminToken = adminToken,
                payload = productPayload(uniqueCode(), ProductType.GOLD, nav = "88.12345678"),
            ).id
        deleteRedisKeys("spiko:cache:product-*")

        verifyCachePopulated(adminToken, productId, expectedNav = "88.12345678")

        val catalogEpochBefore = readEpoch(CATALOG_EPOCH_KEY)
        val priceEpochBefore = readEpoch("$PRICE_EPOCH_PREFIX$productId")

        val updateRes =
            patchJson(
                path = "/api/v1/admin/products/$productId/price",
                payload = mapOf("navPrice" to "92.65432100", "expectedVersion" to 0),
                bearerToken = adminToken,
            )
        assertThat(updateRes.status).isEqualTo(HttpStatus.OK)

        assertThat(stringRedisTemplate.hasKey("$ITEM_CACHE_PREFIX$productId")).isFalse()
        assertThat(readEpoch(CATALOG_EPOCH_KEY)).isGreaterThan(catalogEpochBefore)
        assertThat(readEpoch("$PRICE_EPOCH_PREFIX$productId")).isGreaterThan(priceEpochBefore)

        val freshItem = objectMapper.readTree(get("/api/v1/products/$productId", adminToken).body).path("data")
        assertThat(freshItem.path("currentNav").asString()).isEqualTo("92.65432100")
        assertThat(freshItem.path("version").asLong()).isEqualTo(1L)

        val freshPrices =
            objectMapper
                .readTree(get("/api/v1/products/$productId/prices", adminToken).body)
                .path("data")
        assertThat(freshPrices.path("pagination").path("totalElements").asLong()).isEqualTo(2L)
        assertThat(
            freshPrices
                .path("items")
                .get(0)
                .path("navPrice")
                .asString(),
        ).isEqualTo("92.65432100")
    }

    @Test
    fun `admin create product supports optional idempotency, replay, conflict, and duplicate code`() {
        val adminToken = seedUserAndLogin("prod-create-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val noKeyPayload = productPayload(uniqueCode(), ProductType.MONEY_MARKET, nav = "101.25000000")
        val created = createProductViaApi(adminToken, noKeyPayload)

        assertThat(countPriceHistory(created.id)).isEqualTo(1)
        assertThat(countOutboxEvents(created.id, "ProductCreated")).isEqualTo(1)

        val idemCode = uniqueCode()
        val idemKey = "prod-create-${UuidV7.next()}"
        val idemPayload = productPayload(idemCode, ProductType.BOND, nav = "99.50000000")
        val firstRes = postJson("/api/v1/admin/products", idemPayload, adminToken, idemKey)
        assertThat(firstRes.status).isEqualTo(HttpStatus.CREATED)
        assertThat(firstRes.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isNull()
        val firstId = textAt(objectMapper.readTree(firstRes.body), "data", "id")

        val replayRes = postJson("/api/v1/admin/products", idemPayload, adminToken, idemKey)
        assertThat(replayRes.status).isEqualTo(HttpStatus.CREATED)
        assertThat(replayRes.headers.getFirst(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED)).isEqualTo("true")
        assertThat(textAt(objectMapper.readTree(replayRes.body), "data", "id")).isEqualTo(firstId)

        val conflictRes =
            postJson(
                "/api/v1/admin/products",
                productPayload(idemCode, ProductType.BOND, nav = "120.00000000"),
                adminToken,
                idemKey,
            )
        assertErrorCode(conflictRes, HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_CONFLICT")

        val duplicateRes =
            postJson(
                "/api/v1/admin/products",
                productPayload(idemCode.lowercase(), ProductType.BOND, nav = "99.50000000"),
                adminToken,
            )
        assertErrorCode(duplicateRes, HttpStatus.CONFLICT, "RESOURCE_ALREADY_EXISTS")
    }

    @Test
    fun `admin price update appends DESC history, enforces optimistic locking, and handles concurrent race`() {
        val adminToken = seedUserAndLogin("prod-race-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val productId =
            createProductViaApi(
                adminToken,
                productPayload(uniqueCode(), ProductType.EQUITY, nav = "100.00000000"),
            ).id

        val sequentialRes =
            patchJson(
                "/api/v1/admin/products/$productId/price",
                mapOf("navPrice" to "105.50000000", "expectedVersion" to 0),
                adminToken,
            )
        assertThat(sequentialRes.status).isEqualTo(HttpStatus.OK)
        val seqData = objectMapper.readTree(sequentialRes.body).path("data")
        assertThat(seqData.path("version").asLong()).isEqualTo(1L)
        assertThat(seqData.path("currentNav").asString()).isEqualTo("105.50000000")

        val history = queryPriceHistoryDesc(productId)
        assertThat(history).hasSize(2)
        assertThat(history[0]).isEqualByComparingTo(BigDecimal("105.50000000"))
        assertThat(history[1]).isEqualByComparingTo(BigDecimal("100.00000000"))

        val staleRes =
            patchJson(
                "/api/v1/admin/products/$productId/price",
                mapOf("navPrice" to "106.00000000", "expectedVersion" to 0),
                adminToken,
            )
        assertErrorCode(staleRes, HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", expectRetryable = true)
        assertThat(countPriceHistory(productId)).isEqualTo(2)

        verifyConcurrentPriceRace(adminToken, productId)
    }

    @Test
    fun `admin status update toggles catalog visibility, evicts cache, writes outbox, and enforces version`() {
        val adminToken = seedUserAndLogin("prod-status-admin-${UuidV7.next()}@spiko.fin", "ADMIN")
        val productId =
            createProductViaApi(
                adminToken,
                productPayload(uniqueCode(), ProductType.MUTUAL_FUND, nav = "50.00000000"),
            ).id

        assertThat(get("/api/v1/products/$productId", adminToken).status).isEqualTo(HttpStatus.OK)
        assertThat(stringRedisTemplate.hasKey("$ITEM_CACHE_PREFIX$productId")).isTrue()

        val suspendRes = patchStatus(adminToken, productId, "SUSPENDED", expectedVersion = 0)
        assertThat(suspendRes.status).isEqualTo(HttpStatus.OK)
        assertThat(responseVersion(suspendRes)).isEqualTo(1L)
        assertThat(stringRedisTemplate.hasKey("$ITEM_CACHE_PREFIX$productId")).isFalse()
        assertThat(countOutboxEvents(productId, "ProductStatusUpdated")).isEqualTo(1)

        assertThat(listProductIds("/api/v1/products", adminToken)).doesNotContain(productId.toString())
        assertThat(listProductIds("/api/v1/admin/products", adminToken)).contains(productId.toString())
        assertThat(listProductIds("/api/v1/products?status=SUSPENDED", adminToken)).contains(productId.toString())

        val reactivateRes = patchStatus(adminToken, productId, "ACTIVE", expectedVersion = 1)
        assertThat(reactivateRes.status).isEqualTo(HttpStatus.OK)
        assertThat(responseVersion(reactivateRes)).isEqualTo(2L)
        assertThat(listProductIds("/api/v1/products", adminToken)).contains(productId.toString())

        val staleStatusRes = patchStatus(adminToken, productId, "SUSPENDED", expectedVersion = 1)
        assertErrorCode(staleStatusRes, HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", expectRetryable = true)
    }

    private fun patchStatus(
        adminToken: String,
        productId: UUID,
        status: String,
        expectedVersion: Long,
    ): HttpResult =
        patchJson(
            "/api/v1/admin/products/$productId/status",
            mapOf("status" to status, "expectedVersion" to expectedVersion),
            adminToken,
        )

    private fun responseVersion(res: HttpResult): Long =
        objectMapper
            .readTree(res.body)
            .path("data")
            .path("version")
            .asLong()

    @Test
    fun `RBAC and authentication enforce 403 for non-admins and 401 for unauthenticated requests`() {
        val investorToken = registerInvestor("prod-rbac-inv-${UuidV7.next()}@spiko.fin")
        val auditorToken = seedUserAndLogin("prod-rbac-aud-${UuidV7.next()}@spiko.fin", "AUDITOR")
        val targetId = SEEDED_PRODUCT_IDS.first().value

        listOf(investorToken, auditorToken).forEach { token ->
            assertAdminEndpointsStatus(token, targetId, HttpStatus.FORBIDDEN, "FORBIDDEN")
        }

        assertThat(get("/api/v1/products").status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(get("/api/v1/products/$targetId").status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(get("/api/v1/products/$targetId/prices").status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertAdminEndpointsStatus(null, targetId, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED")
    }

    @Test
    fun `getProductsByIds returns all 5 seeded products in one batch and emptyMap for empty input`() {
        val batch = getProductUseCase.getProductsByIds(SEEDED_PRODUCT_IDS)
        assertThat(batch).hasSize(5)
        assertThat(batch.keys).containsExactlyInAnyOrderElementsOf(SEEDED_PRODUCT_IDS)
        assertThat(batch.values.map { it.code }).containsExactlyInAnyOrderElementsOf(SEEDED_CODES_BY_TYPE.values)
        assertThat(getProductUseCase.getProductsByIds(emptyList())).isEmpty()
    }

    private fun verifySeededPagination(token: String) {
        val page0Res = get("/api/v1/products?page=0&size=2", token)
        assertThat(page0Res.status).isEqualTo(HttpStatus.OK)
        val page0Data = objectMapper.readTree(page0Res.body).path("data")
        assertThat(page0Data.path("items").size()).isEqualTo(2)
        assertPagination(page0Data.path("pagination"), page = 0, size = 2, hasNext = true, hasPrevious = false)

        val page2Res = get("/api/v1/products?page=2&size=2", token)
        assertThat(page2Res.status).isEqualTo(HttpStatus.OK)
        val page2Data = objectMapper.readTree(page2Res.body).path("data")
        assertThat(page2Data.path("items").size()).isEqualTo(1)
        assertPagination(page2Data.path("pagination"), page = 2, size = 2, hasNext = false, hasPrevious = true)
    }

    private fun verifyCachePopulated(
        token: String,
        productId: UUID,
        expectedNav: String,
    ) {
        val itemRes = get("/api/v1/products/$productId", token)
        assertThat(itemRes.status).isEqualTo(HttpStatus.OK)
        val cachedItemRaw = stringRedisTemplate.opsForValue().get("$ITEM_CACHE_PREFIX$productId")
        assertThat(cachedItemRaw).isNotNull
        assertThat(cachedItemRaw).contains("\"currentNav\":\"$expectedNav\"")
        assertThat(cachedItemRaw).contains("\"minInvestmentAmount\":\"25.0000\"")

        assertThat(get("/api/v1/products/$productId/prices", token).status).isEqualTo(HttpStatus.OK)
        val priceKeys = stringRedisTemplate.keys("spiko:cache:product-prices:list:v*:$productId:*")
        assertThat(priceKeys).isNotEmpty

        assertThat(get("/api/v1/products?productType=GOLD", token).status).isEqualTo(HttpStatus.OK)
        val catalogListKeys = stringRedisTemplate.keys("spiko:cache:product-catalog:list:v*")
        assertThat(catalogListKeys).isNotEmpty
    }

    private fun verifyConcurrentPriceRace(
        adminToken: String,
        productId: UUID,
    ) {
        val results =
            runConcurrently(CONCURRENT_RACE_THREADS) {
                patchJson(
                    path = "/api/v1/admin/products/$productId/price",
                    payload = mapOf("navPrice" to "111.25000000", "expectedVersion" to 1),
                    bearerToken = adminToken,
                )
            }
        val succeeded = results.filter { it.status == HttpStatus.OK }
        val conflicted = results.filter { it.status == HttpStatus.CONFLICT }
        assertThat(succeeded).hasSize(1)
        assertThat(conflicted).hasSize(CONCURRENT_RACE_THREADS - 1)
        conflicted.forEach { res ->
            assertErrorCode(res, HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", expectRetryable = true)
        }
        assertThat(countPriceHistory(productId)).isEqualTo(3)
    }

    private fun assertAdminEndpointsStatus(
        token: String?,
        productId: UUID,
        expectedStatus: HttpStatus,
        expectedCode: String,
    ) {
        assertErrorCode(get("/api/v1/admin/products", token), expectedStatus, expectedCode)
        assertErrorCode(
            postJson("/api/v1/admin/products", productPayload(uniqueCode(), ProductType.GOLD, "90.00000000"), token),
            expectedStatus,
            expectedCode,
        )
        assertErrorCode(
            patchJson(
                "/api/v1/admin/products/$productId/price",
                mapOf("navPrice" to "99.00000000", "expectedVersion" to 0),
                token,
            ),
            expectedStatus,
            expectedCode,
        )
        assertErrorCode(
            patchJson(
                "/api/v1/admin/products/$productId/status",
                mapOf("status" to "SUSPENDED", "expectedVersion" to 0),
                token,
            ),
            expectedStatus,
            expectedCode,
        )
    }

    private fun createProductViaApi(
        adminToken: String,
        payload: Map<String, Any>,
    ): CreatedProductRef {
        val res = postJson("/api/v1/admin/products", payload, adminToken)
        assertThat(res.status).isEqualTo(HttpStatus.CREATED)
        val data = objectMapper.readTree(res.body).path("data")
        return CreatedProductRef(
            id = UUID.fromString(data.path("id").asString()),
            code = data.path("code").asString(),
        )
    }

    private fun listProductIds(
        path: String,
        token: String,
    ): List<String> {
        val res = get(path, token)
        assertThat(res.status).isEqualTo(HttpStatus.OK)
        val items = objectMapper.readTree(res.body).path("data").path("items")
        return jsonArrayValues(items).map { it.path("id").asString() }
    }

    private fun jsonArrayValues(arrayNode: JsonNode): List<JsonNode> =
        (0 until arrayNode.size()).map { arrayNode.get(it) }

    private fun productPayload(
        code: String,
        type: ProductType,
        nav: String,
    ): Map<String, Any> =
        mapOf(
            "code" to code,
            "name" to "Integration Test ${type.name} Fund",
            "productType" to type.name,
            "currency" to "USD",
            "currentNav" to nav,
            "minInvestmentAmount" to "25.0000",
            "feeBps" to 15,
        )

    private fun assertPagination(
        pagination: JsonNode,
        page: Int,
        size: Int,
        hasNext: Boolean,
        hasPrevious: Boolean,
    ) {
        assertThat(pagination.path("page").asInt()).isEqualTo(page)
        assertThat(pagination.path("size").asInt()).isEqualTo(size)
        assertThat(pagination.path("totalElements").asLong()).isEqualTo(5L)
        assertThat(pagination.path("totalPages").asInt()).isEqualTo(3)
        assertThat(pagination.path("hasNext").asBoolean()).isEqualTo(hasNext)
        assertThat(pagination.path("hasPrevious").asBoolean()).isEqualTo(hasPrevious)
    }

    private fun assertErrorCode(
        res: HttpResult,
        expectedStatus: HttpStatus,
        expectedCode: String,
        expectRetryable: Boolean? = null,
    ) {
        assertThat(res.status).isEqualTo(expectedStatus)
        val json = objectMapper.readTree(res.body)
        assertThat(json.path("success").asBoolean()).isFalse()
        assertThat(textAt(json, "error", "code")).isEqualTo(expectedCode)
        if (expectRetryable != null) {
            assertThat(json.path("error").path("retryable").asBoolean()).isEqualTo(expectRetryable)
        }
    }

    private fun registerInvestor(email: String): String {
        val res =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email, "password" to DEFAULT_PASSWORD, "fullName" to "Product Investor"),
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

    private fun countPriceHistory(productId: UUID): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_price_history WHERE product_id = ?",
                Int::class.java,
                productId,
            ),
        )

    private fun countOutboxEvents(
        aggregateId: UUID,
        eventType: String,
    ): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM outbox_events
                WHERE aggregate_type = 'INVESTMENT_PRODUCT' AND aggregate_id = ? AND event_type = ?
                """.trimIndent(),
                Int::class.java,
                aggregateId,
                eventType,
            ),
        )

    private fun queryPriceHistoryDesc(productId: UUID): List<BigDecimal> =
        jdbcTemplate
            .queryForList(
                """
                SELECT nav_price FROM product_price_history
                WHERE product_id = ?
                ORDER BY effective_at DESC, id DESC
                """.trimIndent(),
                BigDecimal::class.java,
                productId,
            ).filterNotNull()

    private fun readEpoch(key: String): Long = stringRedisTemplate.opsForValue().get(key)?.toLong() ?: 0L

    private fun deleteRedisKeys(pattern: String) {
        val keys = stringRedisTemplate.keys(pattern)
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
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
            }.exchange { _, res ->
                HttpResult(
                    status = HttpStatus.valueOf(res.statusCode.value()),
                    headers = res.headers,
                    body = res.bodyTo(String::class.java) ?: "",
                )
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
            .exchange { _, res ->
                HttpResult(
                    status = HttpStatus.valueOf(res.statusCode.value()),
                    headers = res.headers,
                    body = res.bodyTo(String::class.java) ?: "",
                )
            }

    private fun uniqueCode(): String = "$TEST_CODE_PREFIX${UuidV7.next()}"

    private fun textAt(
        root: JsonNode,
        vararg segments: String,
    ): String = segments.fold(root) { node, seg -> node.path(seg) }.asString()

    private data class HttpResult(
        val status: HttpStatus,
        val headers: HttpHeaders,
        val body: String,
    )

    private data class CreatedProductRef(
        val id: UUID,
        val code: String,
    )

    companion object {
        private const val DEFAULT_PASSWORD = "StrongPassword123!"
        private const val TEST_CODE_PREFIX = "IT-PROD-"
        private const val TEST_USER_EMAIL_PATTERN = "prod-%@spiko.fin"
        private const val CONCURRENT_RACE_THREADS = 5
        private const val ITEM_CACHE_PREFIX = "spiko:cache:product-catalog:item:"
        private const val CATALOG_EPOCH_KEY = "spiko:cache:product-catalog:epoch"
        private const val PRICE_EPOCH_PREFIX = "spiko:cache:product-prices:epoch:"

        private val SEEDED_CODES_BY_TYPE =
            linkedMapOf(
                ProductType.MONEY_MARKET to "SPIKO-MMF-USD",
                ProductType.BOND to "SPIKO-BND-USD",
                ProductType.MUTUAL_FUND to "SPIKO-MF-USD",
                ProductType.EQUITY to "SPIKO-EQ-USD",
                ProductType.GOLD to "SPIKO-GLD-USD",
            )

        private val SEEDED_PRODUCT_IDS =
            listOf(
                ProductId(UUID.fromString("00000000-0000-7000-8000-000000000101")),
                ProductId(UUID.fromString("00000000-0000-7000-8000-000000000102")),
                ProductId(UUID.fromString("00000000-0000-7000-8000-000000000103")),
                ProductId(UUID.fromString("00000000-0000-7000-8000-000000000104")),
                ProductId(UUID.fromString("00000000-0000-7000-8000-000000000105")),
            )
    }
}
