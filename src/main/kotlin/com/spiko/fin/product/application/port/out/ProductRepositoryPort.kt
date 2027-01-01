package com.spiko.fin.product.application.port.out

import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId

/**
 * Outbound persistence port for investment products and append-only NAV price history.
 */
interface ProductRepositoryPort {
    fun findAll(
        productType: ProductType?,
        status: ProductStatus?,
        page: Int,
        size: Int,
    ): ProductPage

    fun findById(productId: ProductId): InvestmentProduct?

    fun findByIdForShare(productId: ProductId): InvestmentProduct?

    fun findAllByIds(productIds: Collection<ProductId>): Map<ProductId, InvestmentProduct>

    fun existsByCode(code: String): Boolean

    fun create(
        product: InvestmentProduct,
        initialPricePoint: ProductPricePoint,
    ): InvestmentProduct

    fun updateWithPricePoint(
        product: InvestmentProduct,
        pricePoint: ProductPricePoint,
    ): InvestmentProduct

    fun update(product: InvestmentProduct): InvestmentProduct

    fun findPriceHistory(
        productId: ProductId,
        page: Int,
        size: Int,
    ): ProductPricePage
}
