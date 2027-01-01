package com.spiko.fin.portfolio.domain

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import java.math.BigDecimal
import java.time.Instant

/**
 * Mark-to-market valuation snapshot for a single investor holding position.
 */
data class HoldingValuation(
    val holdingId: HoldingId,
    val productId: ProductId,
    val productCode: String,
    val productName: String,
    val productType: ProductType,
    val currency: String,
    val units: Quantity,
    val avgCostBasis: BigDecimal,
    val totalCostBasis: Money,
    val currentNav: BigDecimal,
    val marketValue: Money,
    val unrealizedPnl: Money,
    val unrealizedPnlPct: BigDecimal,
    val realizedPnl: Money,
    val updatedAt: Instant,
) {
    companion object {
        fun calculate(
            holding: PortfolioHolding,
            product: InvestmentProduct,
        ): HoldingValuation {
            if (holding.productId != product.id) {
                throw ValidationException(
                    message = "Holding productId '${holding.productId}' does not match product '${product.id}'.",
                    details = listOf(ErrorDetail(field = "productId", reason = "Holding and product mismatch")),
                )
            }
            if (holding.currency != product.currency) {
                throw CurrencyMismatchException(
                    expectedCurrency = product.currency,
                    actualCurrency = holding.currency,
                )
            }

            val marketValue = Money.of(holding.units.units.multiply(product.currentNav), product.currency)
            val unrealizedPnl = marketValue - holding.totalCostBasis
            val unrealizedPnlPct =
                FinancialRounding.calculatePercentage(unrealizedPnl.amount, holding.totalCostBasis.amount)

            return HoldingValuation(
                holdingId = holding.id,
                productId = holding.productId,
                productCode = product.code,
                productName = product.name,
                productType = product.productType,
                currency = product.currency,
                units = holding.units,
                avgCostBasis = holding.avgCostBasis,
                totalCostBasis = holding.totalCostBasis,
                currentNav = product.currentNav,
                marketValue = marketValue,
                unrealizedPnl = unrealizedPnl,
                unrealizedPnlPct = unrealizedPnlPct,
                realizedPnl = holding.realizedPnl,
                updatedAt = holding.updatedAt,
            )
        }
    }
}

/**
 * Aggregated portfolio market value and percentage share for a single [ProductType].
 */
data class AssetAllocation(
    val productType: ProductType,
    val marketValue: Money,
    val allocationPct: BigDecimal,
)

/**
 * Complete mark-to-market portfolio summary combining cash balance, active holdings,
 * lifetime realized P&L (including closed positions), and allocation breakdown by asset class.
 */
data class PortfolioSummary(
    val userId: UserId,
    val currency: String,
    val cashBalance: Money,
    val totalCostBasis: Money,
    val totalMarketValue: Money,
    val totalNetWorth: Money,
    val totalUnrealizedPnl: Money,
    val totalUnrealizedPnlPct: BigDecimal,
    val totalRealizedPnl: Money,
    val holdings: List<HoldingValuation>,
    val allocationByProductType: List<AssetAllocation>,
    val valuedAt: Instant,
) {
    companion object {
        fun assemble(
            userId: UserId,
            cashBalance: Money,
            allValuations: List<HoldingValuation>,
            valuedAt: Instant,
        ): PortfolioSummary {
            val currency = cashBalance.currency
            allValuations.forEach { valuation ->
                if (valuation.currency != currency) {
                    throw CurrencyMismatchException(expectedCurrency = currency, actualCurrency = valuation.currency)
                }
            }

            val activeHoldings =
                allValuations
                    .filter { it.units.isPositive() }
                    .sortedWith(compareByDescending<HoldingValuation> { it.marketValue }.thenBy { it.productCode })

            val totalCostBasis = activeHoldings.fold(Money.zero(currency)) { acc, h -> acc + h.totalCostBasis }
            val totalMarketValue = activeHoldings.fold(Money.zero(currency)) { acc, h -> acc + h.marketValue }
            val totalNetWorth = cashBalance + totalMarketValue
            val totalUnrealizedPnl = totalMarketValue - totalCostBasis
            val totalUnrealizedPnlPct =
                FinancialRounding.calculatePercentage(totalUnrealizedPnl.amount, totalCostBasis.amount)
            val totalRealizedPnl = allValuations.fold(Money.zero(currency)) { acc, h -> acc + h.realizedPnl }
            val allocations = buildAllocations(activeHoldings, totalMarketValue, currency)

            return PortfolioSummary(
                userId = userId,
                currency = currency,
                cashBalance = cashBalance,
                totalCostBasis = totalCostBasis,
                totalMarketValue = totalMarketValue,
                totalNetWorth = totalNetWorth,
                totalUnrealizedPnl = totalUnrealizedPnl,
                totalUnrealizedPnlPct = totalUnrealizedPnlPct,
                totalRealizedPnl = totalRealizedPnl,
                holdings = activeHoldings,
                allocationByProductType = allocations,
                valuedAt = valuedAt,
            )
        }

        private fun buildAllocations(
            activeHoldings: List<HoldingValuation>,
            totalMarketValue: Money,
            currency: String,
        ): List<AssetAllocation> {
            if (totalMarketValue.isZero()) {
                return emptyList()
            }
            return activeHoldings
                .groupBy { it.productType }
                .map { (productType, group) ->
                    val typeValue = group.fold(Money.zero(currency)) { acc, h -> acc + h.marketValue }
                    AssetAllocation(
                        productType = productType,
                        marketValue = typeValue,
                        allocationPct =
                            FinancialRounding.calculatePercentage(typeValue.amount, totalMarketValue.amount),
                    )
                }.sortedWith(compareByDescending<AssetAllocation> { it.marketValue }.thenBy { it.productType.name })
        }
    }
}
