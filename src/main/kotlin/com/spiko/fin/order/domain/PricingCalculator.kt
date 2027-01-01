package com.spiko.fin.order.domain

import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.Quantity
import java.math.BigDecimal

/**
 * Pure domain calculator for BUY and SELL order pricing, routing every rounding operation
 * exclusively through [FinancialRounding].
 */
object PricingCalculator {
    fun calculateBuy(
        grossAmount: Money,
        navPrice: BigDecimal,
        feeBps: Int,
    ): OrderQuote {
        grossAmount.requirePositive("amount")
        val executedNav = validateAndRoundNav(navPrice)
        val units = Quantity.fromBuyAllocation(grossAmount.amount, executedNav).requirePositive("units")
        val feeAmount = Money.of(FinancialRounding.calculateFee(grossAmount.amount, feeBps), grossAmount.currency)
        val netAmount = grossAmount + feeAmount
        return OrderQuote(
            side = OrderSide.BUY,
            units = units,
            executedNav = executedNav,
            grossAmount = grossAmount,
            feeAmount = feeAmount,
            netAmount = netAmount,
        )
    }

    fun calculateSell(
        units: Quantity,
        navPrice: BigDecimal,
        feeBps: Int,
        currency: String = Money.DEFAULT_CURRENCY,
    ): OrderQuote {
        units.requirePositive("units")
        val normalizedCurrency = Money.validateCurrency(currency)
        val executedNav = validateAndRoundNav(navPrice)
        val grossAmount = Money.of(units.units.multiply(executedNav), normalizedCurrency).requirePositive("grossAmount")
        val feeAmount = Money.of(FinancialRounding.calculateFee(grossAmount.amount, feeBps), normalizedCurrency)
        val netAmount = (grossAmount - feeAmount).requirePositive("netAmount")
        return OrderQuote(
            side = OrderSide.SELL,
            units = units,
            executedNav = executedNav,
            grossAmount = grossAmount,
            feeAmount = feeAmount,
            netAmount = netAmount,
        )
    }

    private fun validateAndRoundNav(rawNav: BigDecimal): BigDecimal {
        if (rawNav.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "NAV price must be strictly positive.",
                details = listOf(ErrorDetail(field = "navPrice", reason = "Must be greater than zero")),
            )
        }
        val rounded = FinancialRounding.roundPrice(rawNav)
        if (rounded.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "NAV price must remain strictly positive after rounding to 8 decimal places.",
                details = listOf(ErrorDetail(field = "navPrice", reason = "Rounded NAV price must be > 0")),
            )
        }
        return rounded
    }
}
