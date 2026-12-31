package com.spiko.fin.product.adapter.out.redis

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.application.port.out.ProductCachePort
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.config.RedisConfig
import com.spiko.fin.shared.domain.DomainException
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Redis-backed product catalog and NAV price history cache using O(1) epoch invalidation
 * (zero KEYS/SCAN) and post-commit eviction. Fails open on Redis or serialization errors so
 * PostgreSQL remains authoritative and available.
 */
@Component
class RedisProductCacheAdapter(
    private val redisTemplate: StringRedisTemplate,
    private val objectMapper: ObjectMapper,
) : ProductCachePort {
    private val log = KotlinLogging.logger {}

    override fun getProduct(productId: ProductId): InvestmentProduct? =
        readCached(productItemKey(productId), CachedProductPayload::class.java, CachedProductPayload::toDomain)

    override fun putProduct(product: InvestmentProduct) {
        writeCached(
            key = productItemKey(product.id),
            payload = CachedProductPayload.fromDomain(product),
            ttl = PRODUCT_CACHE_TTL,
        )
    }

    override fun captureCatalogEpoch(): String? = readEpoch(CATALOG_EPOCH_KEY)

    override fun getProductPage(
        query: ListProductsQuery,
        epoch: String,
    ): ProductPage? {
        val key = catalogPageKey(epoch, query.productType, query.status, query.page, query.size)
        return readCached(key, CachedProductPagePayload::class.java, CachedProductPagePayload::toDomain)
    }

    override fun putProductPage(
        query: ListProductsQuery,
        result: ProductPage,
        epoch: String,
    ) {
        val key = catalogPageKey(epoch, query.productType, query.status, query.page, query.size)
        writeCached(key, CachedProductPagePayload.fromDomain(result), PRODUCT_CACHE_TTL)
    }

    override fun capturePriceHistoryEpoch(productId: ProductId): String? = readEpoch(priceEpochKey(productId))

    override fun getPriceHistory(
        query: GetPriceHistoryQuery,
        epoch: String,
    ): ProductPricePage? {
        val key = pricePageKey(epoch, query.productId, query.page, query.size)
        return readCached(key, CachedPricePagePayload::class.java, CachedPricePagePayload::toDomain)
    }

    override fun putPriceHistory(
        query: GetPriceHistoryQuery,
        result: ProductPricePage,
        epoch: String,
    ) {
        val key = pricePageKey(epoch, query.productId, query.page, query.size)
        writeCached(key, CachedPricePagePayload.fromDomain(result), PRICE_CACHE_TTL)
    }

    override fun evictCatalog() {
        runAfterCommit {
            incrementEpochSafely(CATALOG_EPOCH_KEY)
        }
    }

    override fun evictProductAndPrices(productId: ProductId) {
        runAfterCommit {
            deleteKeySafely(productItemKey(productId))
            incrementEpochSafely(CATALOG_EPOCH_KEY)
            incrementEpochSafely(priceEpochKey(productId))
        }
    }

    private fun readEpoch(epochKey: String): String? =
        try {
            val raw = redisTemplate.opsForValue().get(epochKey)
            if (raw.isNullOrBlank()) INITIAL_EPOCH else raw
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Redis cache epoch read failed for key=$epochKey; falling back to database." }
            null
        }

    private fun <T, R> readCached(
        key: String,
        type: Class<T>,
        mapper: (T) -> R,
    ): R? =
        try {
            val raw = redisTemplate.opsForValue().get(key)
            if (raw.isNullOrBlank()) null else mapper(objectMapper.readValue(raw, type))
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Redis cache read failed for key=$key; falling back to database." }
            null
        } catch (ex: JacksonException) {
            log.warn(ex) { "Redis cache deserialization failed for key=$key; falling back to database." }
            null
        } catch (ex: IllegalArgumentException) {
            log.warn(ex) { "Redis cache payload mapping failed for key=$key; falling back to database." }
            null
        } catch (ex: DomainException) {
            log.warn(ex) { "Redis cache payload violated domain invariant for key=$key; falling back to database." }
            null
        }

    private fun writeCached(
        key: String,
        payload: Any,
        ttl: Duration,
    ) {
        try {
            val serialized = objectMapper.writeValueAsString(payload)
            redisTemplate.opsForValue().set(key, serialized, ttl)
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Redis cache write failed for key=$key; ignoring cache population." }
        } catch (ex: JacksonException) {
            log.warn(ex) { "Redis cache serialization failed for key=$key; ignoring cache population." }
        }
    }

    private fun deleteKeySafely(key: String) {
        try {
            redisTemplate.delete(key)
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Redis cache delete failed for key=$key; continuing." }
        }
    }

    private fun incrementEpochSafely(epochKey: String) {
        try {
            redisTemplate.opsForValue().increment(epochKey)
        } catch (ex: DataAccessException) {
            log.warn(ex) { "Redis cache epoch increment failed for key=$epochKey; continuing." }
        }
    }

    private fun runAfterCommit(action: () -> Unit) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        action()
                    }
                },
            )
        } else {
            action()
        }
    }

    private fun productItemKey(productId: ProductId): String = "$CATALOG_PREFIX$ITEM_SEGMENT:${productId.value}"

    private fun catalogPageKey(
        epoch: String,
        productType: ProductType?,
        status: ProductStatus?,
        page: Int,
        size: Int,
    ): String {
        val typeSegment = productType?.name ?: FILTER_ALL
        val statusSegment = status?.name ?: FILTER_ALL
        return "$CATALOG_PREFIX$LIST_SEGMENT:v$epoch:$typeSegment:$statusSegment:$page:$size"
    }

    private fun priceEpochKey(productId: ProductId): String = "$PRICES_PREFIX$EPOCH_SEGMENT:${productId.value}"

    private fun pricePageKey(
        epoch: String,
        productId: ProductId,
        page: Int,
        size: Int,
    ): String = "$PRICES_PREFIX$LIST_SEGMENT:v$epoch:${productId.value}:$page:$size"

    companion object {
        private const val CACHE_PREFIX = "spiko:cache:"
        private const val CATALOG_PREFIX = "$CACHE_PREFIX${RedisConfig.CACHE_PRODUCT_CATALOG}:"
        private const val PRICES_PREFIX = "$CACHE_PREFIX${RedisConfig.CACHE_PRODUCT_PRICES}:"
        private const val ITEM_SEGMENT = "item"
        private const val LIST_SEGMENT = "list"
        private const val EPOCH_SEGMENT = "epoch"
        private const val FILTER_ALL = "ALL"
        private const val INITIAL_EPOCH = "0"
        private const val CATALOG_EPOCH_KEY = "$CATALOG_PREFIX$EPOCH_SEGMENT"
        private const val PRODUCT_TTL_SECONDS = 60L
        private const val PRICE_TTL_SECONDS = 30L
        private val PRODUCT_CACHE_TTL: Duration = Duration.ofSeconds(PRODUCT_TTL_SECONDS)
        private val PRICE_CACHE_TTL: Duration = Duration.ofSeconds(PRICE_TTL_SECONDS)
    }
}

internal data class CachedProductPayload
    @JsonCreator
    constructor(
        @param:JsonProperty("id") val id: UUID,
        @param:JsonProperty("code") val code: String,
        @param:JsonProperty("name") val name: String,
        @param:JsonProperty("productType") val productType: String,
        @param:JsonProperty("currency") val currency: String,
        @param:JsonProperty("currentNav") val currentNav: BigDecimal,
        @param:JsonProperty("minInvestmentAmount") val minInvestmentAmount: BigDecimal,
        @param:JsonProperty("feeBps") val feeBps: Int,
        @param:JsonProperty("status") val status: String,
        @param:JsonProperty("version") val version: Long,
        @param:JsonProperty("updatedAt") val updatedAt: Instant,
    ) {
        fun toDomain(): InvestmentProduct =
            InvestmentProduct(
                id = ProductId(id),
                code = code,
                name = name,
                productType = ProductType.valueOf(productType),
                currency = currency,
                currentNav = FinancialRounding.roundPrice(currentNav),
                minInvestmentAmount = Money.of(minInvestmentAmount, currency),
                feeBps = feeBps,
                status = ProductStatus.valueOf(status),
                version = version,
                updatedAt = updatedAt,
            )

        companion object {
            fun fromDomain(product: InvestmentProduct): CachedProductPayload =
                CachedProductPayload(
                    id = product.id.value,
                    code = product.code,
                    name = product.name,
                    productType = product.productType.name,
                    currency = product.currency,
                    currentNav = product.currentNav,
                    minInvestmentAmount = product.minInvestmentAmount.amount,
                    feeBps = product.feeBps,
                    status = product.status.name,
                    version = product.version,
                    updatedAt = product.updatedAt,
                )
        }
    }

internal data class CachedProductPagePayload
    @JsonCreator
    constructor(
        @param:JsonProperty("items") val items: List<CachedProductPayload>,
        @param:JsonProperty("page") val page: Int,
        @param:JsonProperty("size") val size: Int,
        @param:JsonProperty("totalElements") val totalElements: Long,
        @param:JsonProperty("totalPages") val totalPages: Int,
        @param:JsonProperty("hasNext") val hasNext: Boolean,
        @param:JsonProperty("hasPrevious") val hasPrevious: Boolean,
    ) {
        fun toDomain(): ProductPage =
            ProductPage(
                items = items.map { it.toDomain() },
                page = page,
                size = size,
                totalElements = totalElements,
                totalPages = totalPages,
                hasNext = hasNext,
                hasPrevious = hasPrevious,
            )

        companion object {
            fun fromDomain(page: ProductPage): CachedProductPagePayload =
                CachedProductPagePayload(
                    items = page.items.map(CachedProductPayload::fromDomain),
                    page = page.page,
                    size = page.size,
                    totalElements = page.totalElements,
                    totalPages = page.totalPages,
                    hasNext = page.hasNext,
                    hasPrevious = page.hasPrevious,
                )
        }
    }

internal data class CachedPricePointPayload
    @JsonCreator
    constructor(
        @param:JsonProperty("id") val id: UUID,
        @param:JsonProperty("productId") val productId: UUID,
        @param:JsonProperty("navPrice") val navPrice: BigDecimal,
        @param:JsonProperty("effectiveAt") val effectiveAt: Instant,
    ) {
        fun toDomain(): ProductPricePoint =
            ProductPricePoint(
                id = id,
                productId = ProductId(productId),
                navPrice = FinancialRounding.roundPrice(navPrice),
                effectiveAt = effectiveAt,
            )

        companion object {
            fun fromDomain(point: ProductPricePoint): CachedPricePointPayload =
                CachedPricePointPayload(
                    id = point.id,
                    productId = point.productId.value,
                    navPrice = point.navPrice,
                    effectiveAt = point.effectiveAt,
                )
        }
    }

internal data class CachedPricePagePayload
    @JsonCreator
    constructor(
        @param:JsonProperty("items") val items: List<CachedPricePointPayload>,
        @param:JsonProperty("page") val page: Int,
        @param:JsonProperty("size") val size: Int,
        @param:JsonProperty("totalElements") val totalElements: Long,
        @param:JsonProperty("totalPages") val totalPages: Int,
        @param:JsonProperty("hasNext") val hasNext: Boolean,
        @param:JsonProperty("hasPrevious") val hasPrevious: Boolean,
    ) {
        fun toDomain(): ProductPricePage =
            ProductPricePage(
                items = items.map { it.toDomain() },
                page = page,
                size = size,
                totalElements = totalElements,
                totalPages = totalPages,
                hasNext = hasNext,
                hasPrevious = hasPrevious,
            )

        companion object {
            fun fromDomain(page: ProductPricePage): CachedPricePagePayload =
                CachedPricePagePayload(
                    items = page.items.map(CachedPricePointPayload::fromDomain),
                    page = page.page,
                    size = page.size,
                    totalElements = page.totalElements,
                    totalPages = page.totalPages,
                    hasNext = page.hasNext,
                    hasPrevious = page.hasPrevious,
                )
        }
    }
