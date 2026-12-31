package com.spiko.fin.product.application.port.`in`

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType

/**
 * Filter and pagination parameters for listing products in the catalog.
 */
data class ListProductsQuery(
    val productType: ProductType? = null,
    val status: ProductStatus? = ProductStatus.ACTIVE,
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
 * Paginated slice of investment products.
 */
data class ProductPage(
    val items: List<InvestmentProduct>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)

/**
 * Inbound port for querying the investment product catalog.
 */
interface ListProductsUseCase {
    fun listProducts(query: ListProductsQuery): ProductPage
}
