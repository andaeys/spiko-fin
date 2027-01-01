package com.spiko.fin.order.application.port.`in`

import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal

/**
 * Command to execute an investor SELL order by unit quantity.
 */
data class SellOrderCommand(
    val userId: UserId,
    val productId: ProductId,
    val units: BigDecimal,
    val idempotencyKey: String?,
)

/**
 * Inbound use case for redeeming units of an investment product.
 */
interface SellProductUseCase {
    fun sell(command: SellOrderCommand): OrderExecutionResult
}
