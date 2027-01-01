package com.spiko.fin.product.application.port.`in`

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.shared.domain.ProductId

/**
 * Pagination parameters for reading a product's append-only NAV price history.
 */
data class GetPriceHistoryQuery(
    val productId: ProductId,
    val page: Int = DEFAULT_PAGE,
    val size: Int = DEFAULT_SIZE,
) {
    companion object {
        const val DEFAULT_PAGE = 0
        const val DEFAULT_SIZE = 20
        const val MAX_SIZE = 100
    }
}

/**
 * Paginated slice of historical NAV price points.
 */
data class ProductPricePage(
    val items: List<ProductPricePoint>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)

/**
 * Inbound port for retrieving individual products, batched lookups, and NAV price history.
 */
interface GetProductUseCase {
    fun getProduct(productId: ProductId): InvestmentProduct

    fun getAuthoritativeProductForShare(productId: ProductId): InvestmentProduct

    fun getProductsByIds(productIds: Collection<ProductId>): Map<ProductId, InvestmentProduct>

    fun getPriceHistory(query: GetPriceHistoryQuery): ProductPricePage
}
