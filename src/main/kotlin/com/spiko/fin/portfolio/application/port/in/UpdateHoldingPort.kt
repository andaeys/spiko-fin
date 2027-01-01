package com.spiko.fin.portfolio.application.port.`in`

import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.portfolio.domain.SellHoldingResult
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId

/**
 * Command to increase a holding position following a BUY order execution.
 */
data class ApplyBuyHoldingCommand(
    val userId: UserId,
    val productId: ProductId,
    val units: Quantity,
    val costBasis: Money,
)

/**
 * Command to decrease a holding position following a SELL order execution.
 */
data class ApplySellHoldingCommand(
    val userId: UserId,
    val productId: ProductId,
    val units: Quantity,
    val proceeds: Money,
)

/**
 * Internal cross-module port invoked by `order` execution inside an active ACID transaction.
 */
interface UpdateHoldingPort {
    fun applyBuy(command: ApplyBuyHoldingCommand): PortfolioHolding

    fun applySell(command: ApplySellHoldingCommand): SellHoldingResult
}
