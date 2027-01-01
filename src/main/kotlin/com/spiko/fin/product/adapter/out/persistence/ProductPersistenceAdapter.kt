package com.spiko.fin.product.adapter.out.persistence

import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.application.port.out.ProductRepositoryPort
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.persistence.PostgresLockTimeout
import com.spiko.fin.shared.persistence.SqlStateExtractor
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component

/**
 * JPA outbound persistence adapter for investment products and append-only NAV price history.
 */
@Component
class ProductPersistenceAdapter(
    private val investmentProductJpaRepository: InvestmentProductJpaRepository,
    private val productPriceHistoryJpaRepository: ProductPriceHistoryJpaRepository,
) : ProductRepositoryPort {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    override fun findAll(
        productType: ProductType?,
        status: ProductStatus?,
        page: Int,
        size: Int,
    ): ProductPage {
        val result =
            investmentProductJpaRepository.findFiltered(
                productType = productType,
                status = status,
                pageable = PageRequest.of(page, size),
            )
        return ProductPage(
            items = result.content.map { it.toDomain() },
            page = result.number,
            size = result.size,
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            hasNext = result.hasNext(),
            hasPrevious = result.hasPrevious(),
        )
    }

    override fun findById(productId: ProductId): InvestmentProduct? =
        investmentProductJpaRepository.findById(productId.value).orElse(null)?.toDomain()

    override fun findByIdForShare(productId: ProductId): InvestmentProduct? {
        PostgresLockTimeout.apply(entityManager)
        // Evict any unlocked L1-cached instance first so Hibernate's versioned PESSIMISTIC_READ check
        // neither returns stale fields nor throws StaleObjectStateException after a concurrent update commits.
        entityManager.find(InvestmentProductJpaEntity::class.java, productId.value)?.let(entityManager::detach)
        return investmentProductJpaRepository.findByIdForShare(productId.value)?.toDomain()
    }

    override fun findAllByIds(productIds: Collection<ProductId>): Map<ProductId, InvestmentProduct> {
        if (productIds.isEmpty()) {
            return emptyMap()
        }
        val distinctIds = productIds.map { it.value }.distinct()
        return investmentProductJpaRepository
            .findAllByIdIn(distinctIds)
            .map { it.toDomain() }
            .associateBy { it.id }
    }

    override fun existsByCode(code: String): Boolean = investmentProductJpaRepository.existsByCode(code)

    override fun create(
        product: InvestmentProduct,
        initialPricePoint: ProductPricePoint,
    ): InvestmentProduct {
        // Flush the parent product row first so the FK reference exists under hibernate.order_inserts=true.
        val saved =
            try {
                investmentProductJpaRepository.saveAndFlush(
                    InvestmentProductJpaEntity.fromDomain(product, isNew = true),
                )
            } catch (ex: DataIntegrityViolationException) {
                if (SqlStateExtractor.findSqlState(ex) == SqlStateExtractor.SQLSTATE_UNIQUE_VIOLATION) {
                    throw ResourceAlreadyExistsException(
                        message = "Product with code '${product.code}' already exists.",
                        cause = ex,
                    )
                }
                throw ex
            }
        productPriceHistoryJpaRepository.save(ProductPriceHistoryJpaEntity.fromDomain(initialPricePoint))
        return saved.toDomain()
    }

    override fun updateWithPricePoint(
        product: InvestmentProduct,
        pricePoint: ProductPricePoint,
    ): InvestmentProduct {
        // Flush the versioned update first so optimistic locking fails before appending price history.
        val saved =
            investmentProductJpaRepository.saveAndFlush(
                InvestmentProductJpaEntity.fromDomain(product, isNew = false),
            )
        productPriceHistoryJpaRepository.save(ProductPriceHistoryJpaEntity.fromDomain(pricePoint))
        return saved.toDomain()
    }

    override fun update(product: InvestmentProduct): InvestmentProduct =
        investmentProductJpaRepository
            .saveAndFlush(InvestmentProductJpaEntity.fromDomain(product, isNew = false))
            .toDomain()

    override fun findPriceHistory(
        productId: ProductId,
        page: Int,
        size: Int,
    ): ProductPricePage {
        val result =
            productPriceHistoryJpaRepository.findByProductIdOrderByEffectiveAtDescIdDesc(
                productId = productId.value,
                pageable = PageRequest.of(page, size),
            )
        return ProductPricePage(
            items = result.content.map { it.toDomain() },
            page = result.number,
            size = result.size,
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            hasNext = result.hasNext(),
            hasPrevious = result.hasPrevious(),
        )
    }
}
