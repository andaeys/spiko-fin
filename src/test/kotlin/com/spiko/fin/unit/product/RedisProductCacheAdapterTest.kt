package com.spiko.fin.unit.product

import com.spiko.fin.product.adapter.out.redis.RedisProductCacheAdapter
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
    fun `catalog page cache uses epoch rotation and handles ALL filters`() {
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

        assertThat(adapter.getProductPage(null, ProductStatus.ACTIVE, 0, 20)).isNull()

        adapter.putProductPage(null, ProductStatus.ACTIVE, 0, 20, page)
        assertThat(stored).containsKey(v0Key)
        assertThat(adapter.getProductPage(null, ProductStatus.ACTIVE, 0, 20)).isEqualTo(page)

        stored[epochKey] = "1"
        assertThat(adapter.getProductPage(null, ProductStatus.ACTIVE, 0, 20)).isNull()

        adapter.putProductPage(ProductType.MONEY_MARKET, ProductStatus.ACTIVE, 0, 20, page)
        assertThat(stored).containsKey("spiko:cache:product-catalog:list:v1:MONEY_MARKET:ACTIVE:0:20")
        assertThat(stored).doesNotContainKey(v1Key)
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

        assertThat(adapter.getPriceHistory(productId, 0, 20)).isNull()

        adapter.putPriceHistory(productId, 0, 20, pricePage)
        assertThat(stored).containsKey("spiko:cache:product-prices:list:v0:${productId.value}:0:20")
        val loaded = adapter.getPriceHistory(productId, 0, 20)
        assertThat(loaded).isEqualTo(pricePage)
        assertThat(
            loaded!!
                .items
                .single()
                .navPrice
                .scale(),
        ).isEqualTo(8)

        stored[epochKey] = "2"
        assertThat(adapter.getPriceHistory(productId, 0, 20)).isNull()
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
        assertThat(adapter.getProductPage(null, null, 0, 20)).isNull()
        assertThat(adapter.getPriceHistory(productId, 0, 20)).isNull()

        assertThatCode { adapter.putProduct(sampleProduct) }.doesNotThrowAnyException()
        assertThatCode { adapter.evictCatalog() }.doesNotThrowAnyException()
        assertThatCode { adapter.evictProductAndPrices(productId) }.doesNotThrowAnyException()
    }

    @Test
    fun `fails open and returns null when cached JSON is corrupted`() {
        every { valueOps.get("spiko:cache:product-catalog:item:${productId.value}") } returns "{not-valid-json"

        assertThat(adapter.getProduct(productId)).isNull()
    }
}
