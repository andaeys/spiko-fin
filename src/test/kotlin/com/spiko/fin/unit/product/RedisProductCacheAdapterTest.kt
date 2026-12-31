package com.spiko.fin.unit.product

import com.spiko.fin.product.adapter.out.redis.RedisProductCacheAdapter
import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID

@DisplayName("RedisProductCacheAdapter Unit Tests")
class RedisProductCacheAdapterTest {
    private val redisTemplate = mockk<StringRedisTemplate>(relaxed = true)
    private val valueOps = mockk<ValueOperations<String, String>>(relaxed = true)
    private val objectMapper = JsonMapper.builder().build()
    private val adapter = RedisProductCacheAdapter(redisTemplate, objectMapper)

    private val productId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000101"))
    private val pointId = UUID.fromString("00000000-0000-7000-8000-000000000201")
    private val now = Instant.parse("2026-12-31T01:00:00Z")

    private val sampleProduct =
        InvestmentProduct(
            id = productId,
            code = "SPIKO-MMF-USD",
            name = "Spiko USD Money Market Fund",
            productType = ProductType.MONEY_MARKET,
            currency = "USD",
            currentNav = BigDecimal("100.25000000"),
            minInvestmentAmount = Money.of(BigDecimal("10.5000"), "USD"),
            feeBps = 10,
            status = ProductStatus.ACTIVE,
            version = 3L,
            updatedAt = now,
        )

    private val samplePricePoint =
        ProductPricePoint(
            id = pointId,
            productId = productId,
            navPrice = BigDecimal("100.25123456"),
            effectiveAt = now,
        )

    @BeforeEach
    fun setUp() {
        every { redisTemplate.opsForValue() } returns valueOps
    }

    @Test
    fun `product detail cache round-trips exact scale-8 NAV and scale-4 min investment amount`() {
        val itemKey = "spiko:cache:product-catalog:item:${productId.value}"
        val jsonSlot = slot<String>()
        every { valueOps.set(itemKey, capture(jsonSlot), Duration.ofSeconds(60)) } returns Unit
        every { valueOps.get(itemKey) } answers { if (jsonSlot.isCaptured) jsonSlot.captured else null }

        assertThat(adapter.getProduct(productId)).isNull()

        adapter.putProduct(sampleProduct)
        val cached = adapter.getProduct(productId)

        assertThat(cached).isNotNull
        assertThat(cached).isEqualTo(sampleProduct)
        assertThat(cached!!.currentNav.scale()).isEqualTo(8)
        assertThat(cached.currentNav).isEqualByComparingTo("100.25000000")
        assertThat(cached.minInvestmentAmount.amount.scale()).isEqualTo(4)
        assertThat(cached.minInvestmentAmount.amount).isEqualByComparingTo("10.5000")
    }

    @Test
    fun `catalog page cache uses captured epoch rotation and handles ALL filters`() {
        val epochKey = "spiko:cache:product-catalog:epoch"
        val v0Key = "spiko:cache:product-catalog:list:v0:ALL:ACTIVE:0:20"
        val v1Key = "spiko:cache:product-catalog:list:v1:ALL:ACTIVE:0:20"
        val stored = mutableMapOf<String, String>()

        every { valueOps.get(any<String>()) } answers { stored[firstArg<String>()] }
        every { valueOps.set(any<String>(), any<String>(), Duration.ofSeconds(60)) } answers {
            stored[firstArg<String>()] = secondArg<String>()
        }

        val page =
            ProductPage(
                items = listOf(sampleProduct),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )
        val allActiveQuery = ListProductsQuery(productType = null, status = ProductStatus.ACTIVE, page = 0, size = 20)
        val moneyMarketQuery =
            ListProductsQuery(
                productType = ProductType.MONEY_MARKET,
                status = ProductStatus.ACTIVE,
                page = 0,
                size = 20,
            )

        val initialEpoch = checkNotNull(adapter.captureCatalogEpoch())
        assertThat(initialEpoch).isEqualTo("0")
        assertThat(adapter.getProductPage(allActiveQuery, initialEpoch)).isNull()

        adapter.putProductPage(allActiveQuery, page, initialEpoch)
        assertThat(stored).containsKey(v0Key)
        assertThat(adapter.getProductPage(allActiveQuery, initialEpoch)).isEqualTo(page)

        stored[epochKey] = "1"
        val nextEpoch = checkNotNull(adapter.captureCatalogEpoch())
        assertThat(nextEpoch).isEqualTo("1")
        assertThat(adapter.getProductPage(allActiveQuery, nextEpoch)).isNull()

        adapter.putProductPage(moneyMarketQuery, page, nextEpoch)
        assertThat(stored).containsKey("spiko:cache:product-catalog:list:v1:MONEY_MARKET:ACTIVE:0:20")
        assertThat(stored).doesNotContainKey(v1Key)
    }

    @Test
    fun `putProductPage and putPriceHistory write under pre-captured epoch even after epoch increments`() {
        val catalogEpochKey = "spiko:cache:product-catalog:epoch"
        val priceEpochKey = "spiko:cache:product-prices:epoch:${productId.value}"
        val stored = mutableMapOf<String, String>()

        every { valueOps.get(any<String>()) } answers { stored[firstArg<String>()] }
        every { valueOps.set(any<String>(), any<String>(), any<Duration>()) } answers {
            stored[firstArg<String>()] = secondArg<String>()
        }

        val catalogQuery = ListProductsQuery(productType = null, status = ProductStatus.ACTIVE, page = 0, size = 20)
        val priceQuery = GetPriceHistoryQuery(productId = productId, page = 0, size = 20)
        val page =
            ProductPage(
                items = listOf(sampleProduct),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )
        val pricePage =
            ProductPricePage(
                items = listOf(samplePricePoint),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )

        val capturedCatalogEpoch = checkNotNull(adapter.captureCatalogEpoch())
        val capturedPriceEpoch = checkNotNull(adapter.capturePriceHistoryEpoch(productId))
        stored[catalogEpochKey] = "1"
        stored[priceEpochKey] = "1"

        adapter.putProductPage(catalogQuery, page, capturedCatalogEpoch)
        adapter.putPriceHistory(priceQuery, pricePage, capturedPriceEpoch)

        assertThat(stored).containsKey("spiko:cache:product-catalog:list:v0:ALL:ACTIVE:0:20")
        assertThat(stored).doesNotContainKey("spiko:cache:product-catalog:list:v1:ALL:ACTIVE:0:20")
        assertThat(stored).containsKey("spiko:cache:product-prices:list:v0:${productId.value}:0:20")
        assertThat(stored).doesNotContainKey("spiko:cache:product-prices:list:v1:${productId.value}:0:20")
    }

    @Test
    fun `price history page cache uses per-product epoch key and preserves scale-8 price`() {
        val epochKey = "spiko:cache:product-prices:epoch:${productId.value}"
        val stored = mutableMapOf<String, String>()

        every { valueOps.get(any<String>()) } answers { stored[firstArg<String>()] }
        every { valueOps.set(any<String>(), any<String>(), Duration.ofSeconds(30)) } answers {
            stored[firstArg<String>()] = secondArg<String>()
        }

        val pricePage =
            ProductPricePage(
                items = listOf(samplePricePoint),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )
        val query = GetPriceHistoryQuery(productId = productId, page = 0, size = 20)

        val initialEpoch = checkNotNull(adapter.capturePriceHistoryEpoch(productId))
        assertThat(initialEpoch).isEqualTo("0")
        assertThat(adapter.getPriceHistory(query, initialEpoch)).isNull()

        adapter.putPriceHistory(query, pricePage, initialEpoch)
        assertThat(stored).containsKey("spiko:cache:product-prices:list:v0:${productId.value}:0:20")
        val loaded = checkNotNull(adapter.getPriceHistory(query, initialEpoch))
        assertThat(loaded).isEqualTo(pricePage)
        assertThat(
            loaded
                .items
                .single()
                .navPrice
                .scale(),
        ).isEqualTo(8)

        stored[epochKey] = "2"
        val nextEpoch = checkNotNull(adapter.capturePriceHistoryEpoch(productId))
        assertThat(nextEpoch).isEqualTo("2")
        assertThat(adapter.getPriceHistory(query, nextEpoch)).isNull()
    }

    @Test
    fun `evictions execute immediately when no transaction synchronization is active`() {
        adapter.evictCatalog()
        verify(exactly = 1) { valueOps.increment("spiko:cache:product-catalog:epoch") }

        adapter.evictProductAndPrices(productId)
        verify(exactly = 1) { redisTemplate.delete("spiko:cache:product-catalog:item:${productId.value}") }
        verify(exactly = 2) { valueOps.increment("spiko:cache:product-catalog:epoch") }
        verify(exactly = 1) { valueOps.increment("spiko:cache:product-prices:epoch:${productId.value}") }
    }

    @Test
    fun `evictions are deferred until afterCommit and skipped on rollback`() {
        TransactionSynchronizationManager.initSynchronization()
        try {
            adapter.evictCatalog()
            adapter.evictProductAndPrices(productId)

            verify(exactly = 0) { redisTemplate.delete(any<String>()) }
            verify(exactly = 0) { valueOps.increment(any<String>()) }

            TransactionSynchronizationManager.getSynchronizations().forEach {
                it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK)
            }
            verify(exactly = 0) { redisTemplate.delete(any<String>()) }
            verify(exactly = 0) { valueOps.increment(any<String>()) }

            TransactionSynchronizationManager.getSynchronizations().forEach {
                it.afterCommit()
            }
            verify(exactly = 1) { redisTemplate.delete("spiko:cache:product-catalog:item:${productId.value}") }
            verify(exactly = 2) { valueOps.increment("spiko:cache:product-catalog:epoch") }
            verify(exactly = 1) { valueOps.increment("spiko:cache:product-prices:epoch:${productId.value}") }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    @Test
    fun `fails open on DataAccessException for read write and evict operations`() {
        every { valueOps.get(any<String>()) } throws QueryTimeoutException("Redis down")
        every { valueOps.set(any<String>(), any<String>(), any<Duration>()) } throws QueryTimeoutException("Redis down")
        every { valueOps.increment(any<String>()) } throws QueryTimeoutException("Redis down")
        every { redisTemplate.delete(any<String>()) } throws QueryTimeoutException("Redis down")

        assertThat(adapter.getProduct(productId)).isNull()
        assertThat(adapter.captureCatalogEpoch()).isNull()
        assertThat(adapter.capturePriceHistoryEpoch(productId)).isNull()
        assertThat(adapter.getProductPage(ListProductsQuery(), "0")).isNull()
        assertThat(adapter.getPriceHistory(GetPriceHistoryQuery(productId), "0")).isNull()

        assertThatCode { adapter.putProduct(sampleProduct) }.doesNotThrowAnyException()
        assertThatCode { adapter.evictCatalog() }.doesNotThrowAnyException()
        assertThatCode { adapter.evictProductAndPrices(productId) }.doesNotThrowAnyException()
    }

    @Test
    fun `fails open and returns null when cached JSON is corrupted`() {
        every { valueOps.get("spiko:cache:product-catalog:item:${productId.value}") } returns "{not-valid-json"

        assertThat(adapter.getProduct(productId)).isNull()
    }

    @Test
    fun `fails open and returns null when cached payload contains unknown enum constant`() {
        val unknownEnumPayload =
            """
            {
              "id": "${productId.value}",
              "code": "SPIKO-MMF-USD",
              "name": "Spiko USD Money Market Fund",
              "productType": "REMOVED_TYPE",
              "currency": "USD",
              "currentNav": 100.25000000,
              "minInvestmentAmount": 10.5000,
              "feeBps": 10,
              "status": "ACTIVE",
              "version": 3,
              "updatedAt": "2026-12-31T01:00:00Z"
            }
            """.trimIndent()
        every { valueOps.get("spiko:cache:product-catalog:item:${productId.value}") } returns unknownEnumPayload

        assertThat(adapter.getProduct(productId)).isNull()
    }

    @Test
    fun `fails open and returns null when cached payload violates domain invariant`() {
        val invalidNavPayload =
            """
            {
              "id": "${productId.value}",
              "code": "SPIKO-MMF-USD",
              "name": "Spiko USD Money Market Fund",
              "productType": "MONEY_MARKET",
              "currency": "USD",
              "currentNav": 0.00000000,
              "minInvestmentAmount": 10.5000,
              "feeBps": 10,
              "status": "ACTIVE",
              "version": 3,
              "updatedAt": "2026-12-31T01:00:00Z"
            }
            """.trimIndent()
        every { valueOps.get("spiko:cache:product-catalog:item:${productId.value}") } returns invalidNavPayload

        assertThat(adapter.getProduct(productId)).isNull()
    }
}
