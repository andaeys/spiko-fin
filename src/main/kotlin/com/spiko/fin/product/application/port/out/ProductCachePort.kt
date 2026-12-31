package com.spiko.fin.product.application.port.out

import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.shared.domain.ProductId

/**
 * Outbound cache port for read-heavy product catalog listings, details, and NAV price history.
 *
 * Callers capture the epoch token before querying PostgreSQL and pass that exact token to both
 * read and write operations so concurrent writer invalidations cannot suffer stale-fill races.
 */
interface ProductCachePort {
    fun getProduct(productId: ProductId): InvestmentProduct?

    fun putProduct(product: InvestmentProduct)

    fun captureCatalogEpoch(): String?

    fun getProductPage(
        query: ListProductsQuery,
        epoch: String,
    ): ProductPage?

    fun putProductPage(
        query: ListProductsQuery,
        result: ProductPage,
        epoch: String,
    )

    fun capturePriceHistoryEpoch(productId: ProductId): String?

    fun getPriceHistory(
        query: GetPriceHistoryQuery,
        epoch: String,
    ): ProductPricePage?

    fun putPriceHistory(
        query: GetPriceHistoryQuery,
        result: ProductPricePage,
        epoch: String,
    )

    fun evictCatalog()

    fun evictProductAndPrices(productId: ProductId)
}
