package com.spiko.fin.product.application.port.out

import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId

/**
 * Outbound cache port for read-heavy product catalog listings, details, and NAV price history.
 */
interface ProductCachePort {
    fun getProduct(productId: ProductId): InvestmentProduct?

    fun putProduct(product: InvestmentProduct)

    fun getProductPage(
        productType: ProductType?,
        status: ProductStatus?,
        page: Int,
        size: Int,
    ): ProductPage?

    fun putProductPage(
        productType: ProductType?,
        status: ProductStatus?,
        page: Int,
        size: Int,
        result: ProductPage,
    )

    fun getPriceHistory(
        productId: ProductId,
        page: Int,
        size: Int,
    ): ProductPricePage?

    fun putPriceHistory(
        productId: ProductId,
        page: Int,
        size: Int,
        result: ProductPricePage,
    )

    fun evictCatalog()

    fun evictProductAndPrices(productId: ProductId)
}
