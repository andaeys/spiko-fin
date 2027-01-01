package com.spiko.fin.product.application.service

import com.spiko.fin.product.application.port.`in`.CreateProductCommand
import com.spiko.fin.product.application.port.`in`.CreateProductResult
import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ListProductsUseCase
import com.spiko.fin.product.application.port.`in`.ManageProductUseCase
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.application.port.`in`.UpdateProductNavCommand
import com.spiko.fin.product.application.port.`in`.UpdateProductStatusCommand
import com.spiko.fin.product.application.port.out.ProductCachePort
import com.spiko.fin.product.application.port.out.ProductRepositoryPort
import com.spiko.fin.product.domain.CreatedProduct
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Application service managing the investment product catalog, read-through caching,
 * append-only NAV price history, and audited administrative lifecycle mutations.
 */
@Service
class ProductService(
    private val productRepositoryPort: ProductRepositoryPort,
    private val productCachePort: ProductCachePort,
    private val idempotencyService: IdempotencyService,
    private val outboxEventPublisher: OutboxEventPublisher,
    private val clockProvider: ClockProvider,
    private val auditLogger: AuditLogger,
) : ListProductsUseCase,
    GetProductUseCase,
    ManageProductUseCase {
    @Observed(name = "spiko.product.list")
    @Transactional(readOnly = true)
    override fun listProducts(query: ListProductsQuery): ProductPage {
        validatePagination(page = query.page, size = query.size, maxSize = ListProductsQuery.MAX_SIZE)
        val epoch = productCachePort.captureCatalogEpoch()
        val cached =
            if (epoch != null) {
                productCachePort.getProductPage(query = query, epoch = epoch)
            } else {
                null
            }
        if (cached != null) {
            return cached
        }
        val page =
            productRepositoryPort.findAll(
                productType = query.productType,
                status = query.status,
                page = query.page,
                size = query.size,
            )
        if (epoch != null) {
            productCachePort.putProductPage(query = query, result = page, epoch = epoch)
        }
        return page
    }

    @Observed(name = "spiko.product.get")
    @Transactional(readOnly = true)
    override fun getProduct(productId: ProductId): InvestmentProduct {
        val cached = productCachePort.getProduct(productId)
        if (cached != null) {
            return cached
        }
        val product =
            productRepositoryPort.findById(productId)
                ?: throw ResourceNotFoundException(
                    message = "Investment product '$productId' not found.",
                )
        productCachePort.putProduct(product)
        return product
    }

    @Observed(name = "spiko.product.get-for-share")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun getAuthoritativeProductForShare(productId: ProductId): InvestmentProduct =
        productRepositoryPort.findByIdForShare(productId)
            ?: throw ResourceNotFoundException(
                message = "Investment product '$productId' not found.",
            )

    @Observed(name = "spiko.product.get-batch")
    @Transactional(readOnly = true)
    override fun getProductsByIds(productIds: Collection<ProductId>): Map<ProductId, InvestmentProduct> {
        if (productIds.isEmpty()) {
            return emptyMap()
        }
        return productRepositoryPort.findAllByIds(productIds.toSet())
    }

    @Observed(name = "spiko.product.price-history")
    @Transactional(readOnly = true)
    override fun getPriceHistory(query: GetPriceHistoryQuery): ProductPricePage {
        validatePagination(page = query.page, size = query.size, maxSize = GetPriceHistoryQuery.MAX_SIZE)
        getProduct(query.productId)
        val epoch = productCachePort.capturePriceHistoryEpoch(query.productId)
        val cached =
            if (epoch != null) {
                productCachePort.getPriceHistory(query = query, epoch = epoch)
            } else {
                null
            }
        if (cached != null) {
            return cached
        }
        val history =
            productRepositoryPort.findPriceHistory(
                productId = query.productId,
                page = query.page,
                size = query.size,
            )
        if (epoch != null) {
            productCachePort.putPriceHistory(query = query, result = history, epoch = epoch)
        }
        return history
    }

    @Observed(name = "spiko.product.create")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun createProduct(command: CreateProductCommand): CreateProductResult {
        val created =
            InvestmentProduct.create(
                code = command.code,
                name = command.name,
                productType = command.productType,
                currency = command.currency,
                currentNav = command.currentNav,
                minInvestmentAmount = command.minInvestmentAmount,
                feeBps = command.feeBps,
                now = clockProvider.now(),
            )
        val rawKey = command.idempotencyKey
        if (rawKey != null) {
            val validatedKey = IdempotencyService.validateKey(rawKey)
            val idempotentResult =
                idempotencyService.execute(
                    request =
                        IdempotencyRequest(
                            userId = command.actorId.value,
                            idempotencyKey = validatedKey,
                            operation = OPERATION_CREATE_PRODUCT,
                            requestPayload = toCreatePayload(created.product),
                            responseStatus = HTTP_CREATED,
                        ),
                    responseType = CachedCreatedProductReceipt::class.java,
                ) {
                    toReceipt(persistNewProduct(command.actorId, created))
                }
            return CreateProductResult(
                product = toDomain(idempotentResult.body),
                replayed = idempotentResult.replayed,
            )
        }
        return CreateProductResult(
            product = persistNewProduct(command.actorId, created),
            replayed = false,
        )
    }

    @Observed(name = "spiko.product.update-nav")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun updateNavPrice(command: UpdateProductNavCommand): InvestmentProduct {
        val existing = requireExistingForUpdate(command.productId, command.expectedVersion)
        val navUpdate = existing.updateNav(newNav = command.navPrice, now = clockProvider.now())
        val saved = productRepositoryPort.updateWithPricePoint(navUpdate.product, navUpdate.pricePoint)

        outboxEventPublisher.publish(
            aggregateType = AGGREGATE_TYPE_PRODUCT,
            aggregateId = saved.id.value,
            eventType = EVENT_PRODUCT_NAV_UPDATED,
            payload =
                mapOf(
                    "productId" to saved.id.value.toString(),
                    "code" to saved.code,
                    "previousNav" to existing.currentNav.toPlainString(),
                    "currentNav" to saved.currentNav.toPlainString(),
                    "effectiveAt" to navUpdate.pricePoint.effectiveAt.toString(),
                    "version" to saved.version,
                ),
        )
        productCachePort.evictProductAndPrices(command.productId)
        auditLogger.logFinancialEvent(
            event = AUDIT_PRODUCT_NAV_UPDATED,
            outcome = OUTCOME_SUCCESS,
            actorId = command.actorId.toString(),
            referenceId = saved.id.toString(),
            details =
                mapOf(
                    "code" to saved.code,
                    "previousNav" to existing.currentNav.toPlainString(),
                    "newNav" to saved.currentNav.toPlainString(),
                    "version" to saved.version,
                ),
        )
        return saved
    }

    @Observed(name = "spiko.product.update-status")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun updateStatus(command: UpdateProductStatusCommand): InvestmentProduct {
        val existing = requireExistingForUpdate(command.productId, command.expectedVersion)
        val updated = existing.transitionStatus(targetStatus = command.status, now = clockProvider.now())
        val saved = productRepositoryPort.update(updated)

        outboxEventPublisher.publish(
            aggregateType = AGGREGATE_TYPE_PRODUCT,
            aggregateId = saved.id.value,
            eventType = EVENT_PRODUCT_STATUS_UPDATED,
            payload =
                mapOf(
                    "productId" to saved.id.value.toString(),
                    "code" to saved.code,
                    "previousStatus" to existing.status.name,
                    "status" to saved.status.name,
                    "updatedAt" to saved.updatedAt.toString(),
                    "version" to saved.version,
                ),
        )
        productCachePort.evictProductAndPrices(command.productId)
        auditLogger.logFinancialEvent(
            event = AUDIT_PRODUCT_STATUS_UPDATED,
            outcome = OUTCOME_SUCCESS,
            actorId = command.actorId.toString(),
            referenceId = saved.id.toString(),
            details =
                mapOf(
                    "code" to saved.code,
                    "previousStatus" to existing.status.name,
                    "newStatus" to saved.status.name,
                    "version" to saved.version,
                ),
        )
        return saved
    }

    private fun persistNewProduct(
        actorId: UserId,
        created: CreatedProduct,
    ): InvestmentProduct {
        if (productRepositoryPort.existsByCode(created.product.code)) {
            throw ResourceAlreadyExistsException(
                message = "Investment product with code '${created.product.code}' already exists.",
                details = listOf(ErrorDetail(field = "code", reason = "Product code is already registered")),
            )
        }
        val saved = productRepositoryPort.create(created.product, created.initialPricePoint)
        outboxEventPublisher.publish(
            aggregateType = AGGREGATE_TYPE_PRODUCT,
            aggregateId = saved.id.value,
            eventType = EVENT_PRODUCT_CREATED,
            payload =
                mapOf(
                    "productId" to saved.id.value.toString(),
                    "code" to saved.code,
                    "name" to saved.name,
                    "productType" to saved.productType.name,
                    "currency" to saved.currency,
                    "currentNav" to saved.currentNav.toPlainString(),
                    "minInvestmentAmount" to saved.minInvestmentAmount.toPlainString(),
                    "feeBps" to saved.feeBps,
                    "status" to saved.status.name,
                    "version" to saved.version,
                    "updatedAt" to saved.updatedAt.toString(),
                ),
        )
        productCachePort.evictCatalog()
        auditLogger.logFinancialEvent(
            event = AUDIT_PRODUCT_CREATED,
            outcome = OUTCOME_SUCCESS,
            actorId = actorId.toString(),
            referenceId = saved.id.toString(),
            details =
                mapOf(
                    "code" to saved.code,
                    "productType" to saved.productType.name,
                    "currency" to saved.currency,
                    "currentNav" to saved.currentNav.toPlainString(),
                    "feeBps" to saved.feeBps,
                ),
        )
        return saved
    }

    private fun requireExistingForUpdate(
        productId: ProductId,
        expectedVersion: Long,
    ): InvestmentProduct {
        val existing =
            productRepositoryPort.findById(productId)
                ?: throw ResourceNotFoundException(
                    message = "Investment product '$productId' not found.",
                )
        if (existing.version != expectedVersion) {
            throw ConcurrentModificationException(
                message =
                    "Investment product '$productId' version conflict: " +
                        "expected $expectedVersion but found ${existing.version}.",
            )
        }
        return existing
    }

    private fun validatePagination(
        page: Int,
        size: Int,
        maxSize: Int,
    ) {
        if (page < 0) {
            throw ValidationException(
                message = "Page index must be non-negative.",
                details = listOf(ErrorDetail(field = "page", reason = "Must be greater than or equal to 0")),
            )
        }
        if (size !in 1..maxSize) {
            throw ValidationException(
                message = "Page size must be between 1 and $maxSize.",
                details = listOf(ErrorDetail(field = "size", reason = "Must be between 1 and $maxSize")),
            )
        }
    }

    private fun toCreatePayload(product: InvestmentProduct): CreateProductIdempotencyPayload =
        CreateProductIdempotencyPayload(
            code = product.code,
            name = product.name,
            productType = product.productType.name,
            currency = product.currency,
            currentNav = product.currentNav.toPlainString(),
            minInvestmentAmount = product.minInvestmentAmount.toPlainString(),
            feeBps = product.feeBps,
        )

    private fun toReceipt(product: InvestmentProduct): CachedCreatedProductReceipt =
        CachedCreatedProductReceipt(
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

    private fun toDomain(receipt: CachedCreatedProductReceipt): InvestmentProduct =
        InvestmentProduct(
            id = ProductId(receipt.id),
            code = receipt.code,
            name = receipt.name,
            productType = ProductType.valueOf(receipt.productType),
            currency = receipt.currency,
            currentNav = receipt.currentNav,
            minInvestmentAmount = Money.of(receipt.minInvestmentAmount, receipt.currency),
            feeBps = receipt.feeBps,
            status = ProductStatus.valueOf(receipt.status),
            version = receipt.version,
            updatedAt = receipt.updatedAt,
        )

    internal data class CreateProductIdempotencyPayload(
        val code: String,
        val name: String,
        val productType: String,
        val currency: String,
        val currentNav: String,
        val minInvestmentAmount: String,
        val feeBps: Int,
    )

    internal data class CachedCreatedProductReceipt(
        val id: UUID,
        val code: String,
        val name: String,
        val productType: String,
        val currency: String,
        val currentNav: BigDecimal,
        val minInvestmentAmount: BigDecimal,
        val feeBps: Int,
        val status: String,
        val version: Long,
        val updatedAt: Instant,
    )

    companion object {
        private const val HTTP_CREATED = 201
        private const val OPERATION_CREATE_PRODUCT = "admin_product_create"
        private const val AGGREGATE_TYPE_PRODUCT = "INVESTMENT_PRODUCT"
        private const val EVENT_PRODUCT_CREATED = "ProductCreated"
        private const val EVENT_PRODUCT_NAV_UPDATED = "ProductNavUpdated"
        private const val EVENT_PRODUCT_STATUS_UPDATED = "ProductStatusUpdated"
        private const val AUDIT_PRODUCT_CREATED = "PRODUCT_CREATED"
        private const val AUDIT_PRODUCT_NAV_UPDATED = "PRODUCT_NAV_UPDATED"
        private const val AUDIT_PRODUCT_STATUS_UPDATED = "PRODUCT_STATUS_UPDATED"
        private const val OUTCOME_SUCCESS = "success"
    }
}
