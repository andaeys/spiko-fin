package com.spiko.fin.portfolio.application.port.`in`

import com.spiko.fin.portfolio.domain.HoldingValuation
import com.spiko.fin.portfolio.domain.PortfolioSummary
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId

/**
 * Inbound port for querying an investor's mark-to-market portfolio summary and individual holdings.
 */
interface GetPortfolioUseCase {
    fun getPortfolio(
        userId: UserId,
        currency: String = Money.DEFAULT_CURRENCY,
    ): PortfolioSummary

    fun getHolding(
        userId: UserId,
        productId: ProductId,
    ): HoldingValuation

    fun findHoldingUnitsOrNull(
        userId: UserId,
        productId: ProductId,
    ): Quantity?
}
