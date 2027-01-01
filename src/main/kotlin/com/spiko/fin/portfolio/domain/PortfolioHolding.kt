package com.spiko.fin.portfolio.domain

import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import java.math.BigDecimal
import java.time.Instant

/**
 * Outcome of redeeming units from a [PortfolioHolding] using weighted-average cost basis.
 */
data class SellHoldingResult(
    val holding: PortfolioHolding,
    val costBasisRemoved: Money,
    val tradeRealizedPnl: Money,
)

/**
 * Immutable aggregate tracking an investor's position, all-in weighted-average cost basis,
 * and cumulative realized P&L for a single investment product.
 */
data class PortfolioHolding(
    val id: HoldingId,
    val userId: UserId,
    val productId: ProductId,
    val units: Quantity,
    val avgCostBasis: BigDecimal,
    val totalCostBasis: Money,
    val realizedPnl: Money,
    val version: Long,
    val updatedAt: Instant,
) {
    val currency: String
        get() = totalCostBasis.currency

    init {
        units.requireNonNegative("units")
        if (avgCostBasis.compareTo(BigDecimal.ZERO) < 0) {
            throw InvalidAmountException(
                message = "Average cost basis cannot be negative.",
                details = listOf(ErrorDetail(field = "avgCostBasis", reason = "Must be greater than or equal to zero")),
            )
        }
        totalCostBasis.requireNonNegative("totalCostBasis")
        totalCostBasis.requireSameCurrency(realizedPnl)
        if (version < 0L) {
            throw ValidationException(
                message = "Holding version must be non-negative.",
                details = listOf(ErrorDetail(field = "version", reason = "Must be greater than or equal to 0")),
            )
        }
        if (units.isZero()) {
            validateZeroUnitConsistency()
        }
    }

    fun isActive(): Boolean = units.isPositive()

    /**
     * Re-hydrates monetary fields with the authoritative currency from the product catalog,
     * since `portfolio_holdings` does not duplicate a `currency` column in PostgreSQL.
     */
    fun withCurrency(productCurrency: String): PortfolioHolding {
        val normalized = Money.validateCurrency(productCurrency)
        return copy(
            totalCostBasis = Money.of(totalCostBasis.amount, normalized),
            realizedPnl = Money.of(realizedPnl.amount, normalized),
        )
    }

    /**
     * Applies a purchase using all-in net cost basis (`grossAmount + feeAmount`).
     */
    fun applyBuy(
        boughtUnits: Quantity,
        buyCost: Money,
        now: Instant,
    ): PortfolioHolding {
        boughtUnits.requirePositive("units")
        buyCost.requirePositive("costBasis")
        totalCostBasis.requireSameCurrency(buyCost)

        val newUnits = units + boughtUnits
        val newTotalCostBasis = totalCostBasis + buyCost
        val newAvgCostBasis =
            FinancialRounding.roundPrice(
                FinancialRounding.divideIntermediate(newTotalCostBasis.amount, newUnits.units),
            )
        return copy(
            units = newUnits,
            avgCostBasis = newAvgCostBasis,
            totalCostBasis = newTotalCostBasis,
            updatedAt = now,
        )
    }

    /**
     * Applies a partial or full redemption against net sell proceeds (`grossAmount - feeAmount`).
     * Partial sells preserve [avgCostBasis]; full sells remove the exact remaining [totalCostBasis].
     */
    fun applySell(
        soldUnits: Quantity,
        sellProceeds: Money,
        now: Instant,
    ): SellHoldingResult {
        soldUnits.requirePositive("units")
        sellProceeds.requirePositive("proceeds")
        totalCostBasis.requireSameCurrency(sellProceeds)

        if (soldUnits > units) {
            throw InsufficientHoldingsException(
                details =
                    listOf(
                        ErrorDetail(
                            field = "units",
                            reason = "Requested $soldUnits exceeds available units $units",
                        ),
                    ),
            )
        }

        val remainingUnits = units - soldUnits
        val costRemoved: Money
        val newTotalCostBasis: Money
        val newAvgCostBasis: BigDecimal

        if (remainingUnits.isZero()) {
            costRemoved = totalCostBasis
            newTotalCostBasis = Money.zero(currency)
            newAvgCostBasis = FinancialRounding.roundPrice(BigDecimal.ZERO)
        } else {
            val computedCost = Money.of(avgCostBasis.multiply(soldUnits.units), currency)
            costRemoved = if (computedCost > totalCostBasis) totalCostBasis else computedCost
            newTotalCostBasis = totalCostBasis - costRemoved
            newAvgCostBasis = avgCostBasis
        }

        val tradeRealizedPnl = sellProceeds - costRemoved
        val updatedHolding =
            copy(
                units = remainingUnits,
                avgCostBasis = newAvgCostBasis,
                totalCostBasis = newTotalCostBasis,
                realizedPnl = realizedPnl + tradeRealizedPnl,
                updatedAt = now,
            )
        return SellHoldingResult(
            holding = updatedHolding,
            costBasisRemoved = costRemoved,
            tradeRealizedPnl = tradeRealizedPnl,
        )
    }

    private fun validateZeroUnitConsistency() {
        if (!totalCostBasis.isZero()) {
            throw InvalidAmountException(
                message = "Total cost basis must be zero when holding units are zero.",
                details = listOf(ErrorDetail(field = "totalCostBasis", reason = "Must be zero when units is zero")),
            )
        }
        if (avgCostBasis.compareTo(BigDecimal.ZERO) != 0) {
            throw InvalidAmountException(
                message = "Average cost basis must be zero when holding units are zero.",
                details = listOf(ErrorDetail(field = "avgCostBasis", reason = "Must be zero when units is zero")),
            )
        }
    }

    companion object {
        fun empty(
            userId: UserId,
            productId: ProductId,
            currency: String = Money.DEFAULT_CURRENCY,
            now: Instant,
            id: HoldingId = HoldingId.generate(),
        ): PortfolioHolding =
            PortfolioHolding(
                id = id,
                userId = userId,
                productId = productId,
                units = Quantity.zero(),
                avgCostBasis = FinancialRounding.roundPrice(BigDecimal.ZERO),
                totalCostBasis = Money.zero(currency),
                realizedPnl = Money.zero(currency),
                version = 0L,
                updatedAt = now,
            )
    }
}
