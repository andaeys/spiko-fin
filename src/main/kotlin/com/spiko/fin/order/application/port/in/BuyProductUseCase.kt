package com.spiko.fin.order.application.port.`in`

import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal

/**
 * Command to execute an investor BUY order by gross investment amount.
 */
data class BuyOrderCommand(
    val userId: UserId,
    val productId: ProductId,
    val amount: BigDecimal,
    val currency: String? = null,
    val idempotencyKey: String?,
)

/**
 * Execution receipt returned for both BUY and SELL orders (including idempotent replays).
 */
data class OrderExecutionResult(
    val order: InvestmentOrder,
    val productCode: String,
    val productName: String,
    val productType: ProductType,
    val realizedPnl: Money? = null,
    val replayed: Boolean = false,
)

/**
 * Inbound use case for purchasing units of an investment product.
 */
interface BuyProductUseCase {
    fun buy(command: BuyOrderCommand): OrderExecutionResult
}
