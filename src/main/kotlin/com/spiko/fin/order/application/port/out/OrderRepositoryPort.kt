package com.spiko.fin.order.application.port.out

import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId

/**
 * Raw paginated slice of persisted [InvestmentOrder] records before product metadata enrichment.
 */
data class PersistedOrderPage(
    val items: List<InvestmentOrder>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)

/**
 * Outbound persistence port for immutable investment orders.
 */
interface OrderRepositoryPort {
    fun save(order: InvestmentOrder): InvestmentOrder

    fun findByIdAndUserId(
        orderId: OrderId,
        userId: UserId,
    ): InvestmentOrder?

    fun findByUserId(
        userId: UserId,
        side: OrderSide?,
        productId: ProductId?,
        page: Int,
        size: Int,
    ): PersistedOrderPage
}
