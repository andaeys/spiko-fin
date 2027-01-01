package com.spiko.fin.order.application.port.`in`

import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId

/**
 * Filter and pagination parameters for listing an investor's order history.
 */
data class ListOrdersQuery(
    val userId: UserId,
    val side: OrderSide? = null,
    val productId: ProductId? = null,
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
 * Historical order record enriched with product catalog metadata.
 */
data class OrderHistoryItem(
    val order: InvestmentOrder,
    val productCode: String,
    val productName: String,
    val productType: ProductType,
)

/**
 * Paginated slice of order history records.
 */
data class OrderPage(
    val items: List<OrderHistoryItem>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)

/**
 * Inbound use case for retrieving investor order history and individual order receipts.
 */
interface GetOrdersUseCase {
    fun listOrders(query: ListOrdersQuery): OrderPage

    fun getOrder(
        userId: UserId,
        orderId: OrderId,
    ): OrderHistoryItem
}
