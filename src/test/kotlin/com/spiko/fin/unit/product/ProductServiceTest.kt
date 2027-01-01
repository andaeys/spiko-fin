package com.spiko.fin.unit.product

import com.spiko.fin.product.application.port.`in`.CreateProductCommand
import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.application.port.`in`.UpdateProductNavCommand
import com.spiko.fin.product.application.port.`in`.UpdateProductStatusCommand
import com.spiko.fin.product.application.port.out.ProductCachePort
import com.spiko.fin.product.application.port.out.ProductRepositoryPort
import com.spiko.fin.product.application.service.ProductService
import com.spiko.fin.product.application.service.ProductService.CachedCreatedProductReceipt
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.MissingHeaderException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.idempotency.IdempotentResult
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.outbox.OutboxEventEntity
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("ProductService Unit Tests")
class ProductServiceTest {
    private val fixedInstant = Instant.parse("2026-12-31T02:30:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val productRepositoryPort = mockk<ProductRepositoryPort>()
    private val productCachePort = mockk<ProductCachePort>(relaxed = true)
    private val idempotencyService = mockk<IdempotencyService>()
    private val outboxEventPublisher = mockk<OutboxEventPublisher>()
    private val auditLogger = mockk<AuditLogger>(relaxed = true)

    private val service =
        ProductService(
            productRepositoryPort = productRepositoryPort,
            productCachePort = productCachePort,
            idempotencyService = idempotencyService,
            outboxEventPublisher = outboxEventPublisher,
            clockProvider = clockProvider,
            auditLogger = auditLogger,
        )

    private val adminId = UserId.generate()

    @Test
    fun `listProducts returns cached page on hit without hitting repository`() {
        val query = ListProductsQuery(productType = ProductType.BOND)
        val page = productPage(listOf(sampleProduct()))
        every { productCachePort.captureCatalogEpoch() } returns "3"
        every { productCachePort.getProductPage(query, "3") } returns page

        val result = service.listProducts(query)

        assertThat(result).isEqualTo(page)
        verify(exactly = 0) { productRepositoryPort.findAll(any(), any(), any(), any()) }
    }

    @Test
    fun `listProducts captures epoch before DB read and populates cache with that exact epoch`() {
        val query = ListProductsQuery(page = 1, size = 10)
        val page = productPage(listOf(sampleProduct()))
        every { productCachePort.captureCatalogEpoch() } returns "7"
        every { productCachePort.getProductPage(query, "7") } returns null
        every { productRepositoryPort.findAll(null, ProductStatus.ACTIVE, 1, 10) } returns page

        val result = service.listProducts(query)

        assertThat(result).isEqualTo(page)
        verify(exactly = 1) { productCachePort.captureCatalogEpoch() }
        verify(exactly = 1) { productCachePort.putProductPage(query, page, "7") }
    }

    @Test
    fun `listProducts bypasses cache read and write when epoch capture returns null`() {
        val query = ListProductsQuery(page = 0, size = 20)
        val page = productPage(listOf(sampleProduct()))
        every { productCachePort.captureCatalogEpoch() } returns null
        every { productRepositoryPort.findAll(null, ProductStatus.ACTIVE, 0, 20) } returns page

        val result = service.listProducts(query)

        assertThat(result).isEqualTo(page)
        verify(exactly = 0) { productCachePort.getProductPage(any(), any()) }
        verify(exactly = 0) { productCachePort.putProductPage(any(), any(), any()) }
    }

    @Test
    fun `listProducts rejects invalid pagination bounds`() {
        assertThatThrownBy { service.listProducts(ListProductsQuery(page = -1)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { service.listProducts(ListProductsQuery(size = 0)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { service.listProducts(ListProductsQuery(size = ListProductsQuery.MAX_SIZE + 1)) }
            .isInstanceOf(ValidationException::class.java)
    }

    @Test
    fun `getProduct supports cache hit, cache miss write-through, and throws 404 when missing`() {
        val product = sampleProduct()
        val missingId = ProductId.generate()

        every { productCachePort.getProduct(product.id) } returns product
        assertThat(service.getProduct(product.id)).isEqualTo(product)
        verify(exactly = 0) { productRepositoryPort.findById(product.id) }

        every { productCachePort.getProduct(product.id) } returns null
        every { productRepositoryPort.findById(product.id) } returns product
        assertThat(service.getProduct(product.id)).isEqualTo(product)
        verify(exactly = 1) { productCachePort.putProduct(product) }

        every { productCachePort.getProduct(missingId) } returns null
        every { productRepositoryPort.findById(missingId) } returns null
        assertThatThrownBy { service.getProduct(missingId) }
            .isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `getAuthoritativeProductForShare delegates to FOR SHARE lookup and throws 404 when missing`() {
        val product = sampleProduct()
        val missingId = ProductId.generate()

        every { productRepositoryPort.findByIdForShare(product.id) } returns product
        every { productRepositoryPort.findByIdForShare(missingId) } returns null

        assertThat(service.getAuthoritativeProductForShare(product.id)).isEqualTo(product)
        assertThatThrownBy { service.getAuthoritativeProductForShare(missingId) }
            .isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `getProductsByIds returns empty map for empty input and deduplicates ids for batch query`() {
        assertThat(service.getProductsByIds(emptyList())).isEmpty()
        verify(exactly = 0) { productRepositoryPort.findAllByIds(any()) }

        val p1 = sampleProduct(code = "PROD_1")
        val p2 = sampleProduct(code = "PROD_2")
        val idsSlot = slot<Collection<ProductId>>()
        every { productRepositoryPort.findAllByIds(capture(idsSlot)) } returns mapOf(p1.id to p1, p2.id to p2)

        val result = service.getProductsByIds(listOf(p1.id, p2.id, p1.id))

        assertThat(result).containsOnlyKeys(p1.id, p2.id)
        assertThat(idsSlot.captured).isEqualTo(setOf(p1.id, p2.id))
    }

    @Test
    fun `getPriceHistory validates bounds, checks product existence, and handles cache hit and miss`() {
        val product = sampleProduct()
        val missingId = ProductId.generate()
        val history =
            ProductPricePage(
                items = listOf(ProductPricePoint.create(product.id, product.currentNav, fixedInstant)),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )

        assertThatThrownBy { service.getPriceHistory(GetPriceHistoryQuery(product.id, page = -1)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy {
            service.getPriceHistory(GetPriceHistoryQuery(product.id, size = GetPriceHistoryQuery.MAX_SIZE + 1))
        }.isInstanceOf(ValidationException::class.java)

        every { productCachePort.getProduct(missingId) } returns null
        every { productRepositoryPort.findById(missingId) } returns null
        assertThatThrownBy { service.getPriceHistory(GetPriceHistoryQuery(missingId)) }
            .isInstanceOf(ResourceNotFoundException::class.java)
        verify(exactly = 0) { productRepositoryPort.findPriceHistory(missingId, any(), any()) }

        val historyQuery = GetPriceHistoryQuery(product.id)
        every { productCachePort.getProduct(product.id) } returns product
        every { productCachePort.capturePriceHistoryEpoch(product.id) } returns "5"
        every { productCachePort.getPriceHistory(historyQuery, "5") } returns history
        assertThat(service.getPriceHistory(historyQuery)).isEqualTo(history)
        verify(exactly = 0) { productRepositoryPort.findPriceHistory(product.id, 0, 20) }

        every { productCachePort.getPriceHistory(historyQuery, "5") } returns null
        every { productRepositoryPort.findPriceHistory(product.id, 0, 20) } returns history
        assertThat(service.getPriceHistory(historyQuery)).isEqualTo(history)
        verify(exactly = 1) { productCachePort.putPriceHistory(historyQuery, history, "5") }

        every { productCachePort.capturePriceHistoryEpoch(product.id) } returns null
        assertThat(service.getPriceHistory(historyQuery)).isEqualTo(history)
        verify(exactly = 2) { productCachePort.getPriceHistory(historyQuery, any()) }
        verify(exactly = 1) { productCachePort.putPriceHistory(historyQuery, any(), any()) }
    }

    @Test
    fun `createProduct without idempotency persists product, initial price, outbox, audit, and evicts catalog`() {
        val createdSlot = slot<InvestmentProduct>()
        val priceSlot = slot<ProductPricePoint>()
        every { productRepositoryPort.existsByCode("TBILL_01") } returns false
        every { productRepositoryPort.create(capture(createdSlot), capture(priceSlot)) } answers { firstArg() }
        every {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = any(),
                eventType = "ProductCreated",
                payload = any(),
            )
        } returns mockk<OutboxEventEntity>()

        val result =
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = " tbill_01 ",
                    name = " US Treasury Bill ",
                    productType = ProductType.MONEY_MARKET,
                    currency = " usd ",
                    currentNav = BigDecimal("100.50"),
                    minInvestmentAmount = BigDecimal("1000.00"),
                    feeBps = 15,
                ),
            )

        assertThat(result.replayed).isFalse()
        assertThat(result.product.code).isEqualTo("TBILL_01")
        assertThat(priceSlot.captured.productId).isEqualTo(createdSlot.captured.id)
        assertThat(priceSlot.captured.navPrice).isEqualTo(createdSlot.captured.currentNav)
        verify(exactly = 1) {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = result.product.id.value,
                eventType = "ProductCreated",
                payload = any(),
            )
        }
        verify(exactly = 1) { productCachePort.evictCatalog() }
        verify(exactly = 1) {
            auditLogger.logFinancialEvent(
                event = "PRODUCT_CREATED",
                outcome = "success",
                actorId = adminId.toString(),
                referenceId = result.product.id.toString(),
                details = any(),
            )
        }
    }

    @Test
    fun `createProduct fails fast on invalid domain data and rejects duplicate code`() {
        assertThatThrownBy {
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = "BAD_NAV",
                    name = "Bad Nav",
                    productType = ProductType.EQUITY,
                    currentNav = BigDecimal.ZERO,
                    minInvestmentAmount = BigDecimal("10.00"),
                    feeBps = 10,
                    idempotencyKey = "idem-invalid",
                ),
            )
        }.isInstanceOf(InvalidAmountException::class.java)
        verify(exactly = 0) { idempotencyService.execute(any(), CachedCreatedProductReceipt::class.java, any()) }

        assertThatThrownBy {
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = "BLANK_KEY",
                    name = "Blank Key",
                    productType = ProductType.EQUITY,
                    currentNav = BigDecimal("10.00"),
                    minInvestmentAmount = BigDecimal("10.00"),
                    feeBps = 10,
                    idempotencyKey = "   ",
                ),
            )
        }.isInstanceOf(MissingHeaderException::class.java)

        every { productRepositoryPort.existsByCode("DUP_01") } returns true
        assertThatThrownBy {
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = "DUP_01",
                    name = "Duplicate",
                    productType = ProductType.BOND,
                    currentNav = BigDecimal("100.00"),
                    minInvestmentAmount = BigDecimal("500.00"),
                    feeBps = 20,
                ),
            )
        }.isInstanceOf(ResourceAlreadyExistsException::class.java)
        verify(exactly = 0) { productRepositoryPort.create(any(), any()) }
        verify(exactly = 0) { productCachePort.evictCatalog() }
    }

    @Test
    fun `createProduct with idempotency executes fresh command and returns 201 receipt`() {
        val requestSlot = slot<IdempotencyRequest>()
        every { productRepositoryPort.existsByCode("IDEM_01") } returns false
        every { productRepositoryPort.create(any(), any()) } answers { firstArg() }
        every {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = any(),
                eventType = "ProductCreated",
                payload = any(),
            )
        } returns mockk<OutboxEventEntity>()
        every {
            idempotencyService.execute(
                request = capture(requestSlot),
                responseType = CachedCreatedProductReceipt::class.java,
                block = any(),
            )
        } answers {
            val receipt = thirdArg<() -> CachedCreatedProductReceipt>().invoke()
            IdempotentResult(body = receipt, responseStatus = 201, replayed = false)
        }

        val fresh =
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = "IDEM_01",
                    name = "Idempotent Fund",
                    productType = ProductType.MUTUAL_FUND,
                    currentNav = BigDecimal("50.00"),
                    minInvestmentAmount = BigDecimal("100.00"),
                    feeBps = 25,
                    idempotencyKey = " prod-create-1 ",
                ),
            )

        assertThat(fresh.replayed).isFalse()
        assertThat(requestSlot.captured.idempotencyKey).isEqualTo("prod-create-1")
        assertThat(requestSlot.captured.operation).isEqualTo("admin_product_create")
        assertThat(requestSlot.captured.responseStatus).isEqualTo(201)
        verify(exactly = 1) { productRepositoryPort.create(any(), any()) }
        verify(exactly = 1) { productCachePort.evictCatalog() }
    }

    @Test
    fun `createProduct with idempotency replays cached receipt without side effects`() {
        val expected = sampleProduct(code = "IDEM_01")
        val cachedReceipt =
            CachedCreatedProductReceipt(
                id = expected.id.value,
                code = expected.code,
                name = expected.name,
                productType = expected.productType.name,
                currency = expected.currency,
                currentNav = expected.currentNav,
                minInvestmentAmount = expected.minInvestmentAmount.amount,
                feeBps = expected.feeBps,
                status = expected.status.name,
                version = expected.version,
                updatedAt = expected.updatedAt,
            )
        every {
            idempotencyService.execute(
                request = any(),
                responseType = CachedCreatedProductReceipt::class.java,
                block = any(),
            )
        } returns IdempotentResult(body = cachedReceipt, responseStatus = 201, replayed = true)

        val replayed =
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = expected.code,
                    name = expected.name,
                    productType = expected.productType,
                    currentNav = expected.currentNav,
                    minInvestmentAmount = expected.minInvestmentAmount.amount,
                    feeBps = expected.feeBps,
                    idempotencyKey = "prod-create-1",
                ),
            )

        assertThat(replayed.replayed).isTrue()
        assertThat(replayed.product).isEqualTo(expected)
        verify(exactly = 0) { productRepositoryPort.create(any(), any()) }
        verify(exactly = 0) { outboxEventPublisher.publish(any(), any(), any(), any()) }
        verify(exactly = 0) { productCachePort.evictCatalog() }
    }

    @Test
    fun `createProduct with idempotency propagates conflict exception`() {
        every {
            idempotencyService.execute(
                request = any(),
                responseType = CachedCreatedProductReceipt::class.java,
                block = any(),
            )
        } throws IdempotencyKeyConflictException()

        assertThatThrownBy {
            service.createProduct(
                CreateProductCommand(
                    actorId = adminId,
                    code = "IDEM_01",
                    name = "Different Payload",
                    productType = ProductType.MUTUAL_FUND,
                    currentNav = BigDecimal("75.00"),
                    minInvestmentAmount = BigDecimal("100.00"),
                    feeBps = 25,
                    idempotencyKey = "prod-create-1",
                ),
            )
        }.isInstanceOf(IdempotencyKeyConflictException::class.java)
        verify(exactly = 0) { productRepositoryPort.create(any(), any()) }
        verify(exactly = 0) { productCachePort.evictCatalog() }
    }

    @Test
    fun `updateNavPrice updates NAV with history, outbox, cache eviction, and audit, and guards missing or stale`() {
        val existing = sampleProduct(version = 2L)
        val missingId = ProductId.generate()

        every { productRepositoryPort.findById(missingId) } returns null
        assertThatThrownBy {
            service.updateNavPrice(UpdateProductNavCommand(adminId, missingId, BigDecimal("102.00"), 0L))
        }.isInstanceOf(ResourceNotFoundException::class.java)

        every { productRepositoryPort.findById(existing.id) } returns existing
        assertThatThrownBy {
            service.updateNavPrice(UpdateProductNavCommand(adminId, existing.id, BigDecimal("102.00"), 1L))
        }.isInstanceOf(ConcurrentModificationException::class.java)

        every { productRepositoryPort.updateWithPricePoint(any(), any()) } answers {
            firstArg<InvestmentProduct>().copy(version = 3L)
        }
        every {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = existing.id.value,
                eventType = "ProductNavUpdated",
                payload = any(),
            )
        } returns mockk<OutboxEventEntity>()

        val updated =
            service.updateNavPrice(UpdateProductNavCommand(adminId, existing.id, BigDecimal("102.123456785"), 2L))

        assertThat(updated.currentNav).isEqualTo(BigDecimal("102.12345678"))
        assertThat(updated.version).isEqualTo(3L)
        verify(exactly = 1) {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = existing.id.value,
                eventType = "ProductNavUpdated",
                payload = any(),
            )
        }
        verify(exactly = 1) { productCachePort.evictProductAndPrices(existing.id) }
        verify(exactly = 1) {
            auditLogger.logFinancialEvent(
                event = "PRODUCT_NAV_UPDATED",
                outcome = "success",
                actorId = adminId.toString(),
                referenceId = existing.id.toString(),
                details = any(),
            )
        }
    }

    @Test
    fun `updateStatus transitions status with outbox, cache eviction, and audit, and guards missing or stale`() {
        val existing = sampleProduct(status = ProductStatus.ACTIVE, version = 4L)
        val missingId = ProductId.generate()

        every { productRepositoryPort.findById(missingId) } returns null
        assertThatThrownBy {
            service.updateStatus(UpdateProductStatusCommand(adminId, missingId, ProductStatus.SUSPENDED, 0L))
        }.isInstanceOf(ResourceNotFoundException::class.java)

        every { productRepositoryPort.findById(existing.id) } returns existing
        assertThatThrownBy {
            service.updateStatus(UpdateProductStatusCommand(adminId, existing.id, ProductStatus.SUSPENDED, 3L))
        }.isInstanceOf(ConcurrentModificationException::class.java)

        every { productRepositoryPort.update(any()) } answers {
            firstArg<InvestmentProduct>().copy(version = 5L)
        }
        every {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = existing.id.value,
                eventType = "ProductStatusUpdated",
                payload = any(),
            )
        } returns mockk<OutboxEventEntity>()

        val updated =
            service.updateStatus(UpdateProductStatusCommand(adminId, existing.id, ProductStatus.SUSPENDED, 4L))

        assertThat(updated.status).isEqualTo(ProductStatus.SUSPENDED)
        assertThat(updated.version).isEqualTo(5L)
        verify(exactly = 1) {
            outboxEventPublisher.publish(
                aggregateType = "INVESTMENT_PRODUCT",
                aggregateId = existing.id.value,
                eventType = "ProductStatusUpdated",
                payload = any(),
            )
        }
        verify(exactly = 1) { productCachePort.evictProductAndPrices(existing.id) }
        verify(exactly = 1) {
            auditLogger.logFinancialEvent(
                event = "PRODUCT_STATUS_UPDATED",
                outcome = "success",
                actorId = adminId.toString(),
                referenceId = existing.id.toString(),
                details = any(),
            )
        }
    }

    private fun sampleProduct(
        code: String = "BOND_01",
        status: ProductStatus = ProductStatus.ACTIVE,
        version: Long = 0L,
    ): InvestmentProduct =
        InvestmentProduct(
            id = ProductId.generate(),
            code = code,
            name = "Sample Investment Product",
            productType = ProductType.BOND,
            currency = "USD",
            currentNav = BigDecimal("100.00000000"),
            minInvestmentAmount = Money.of("100.0000", "USD"),
            feeBps = 25,
            status = status,
            version = version,
            updatedAt = fixedInstant,
        )

    private fun productPage(items: List<InvestmentProduct>): ProductPage =
        ProductPage(
            items = items,
            page = 0,
            size = 20,
            totalElements = items.size.toLong(),
            totalPages = if (items.isEmpty()) 0 else 1,
            hasNext = false,
            hasPrevious = false,
        )
}
