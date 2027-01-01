package com.spiko.fin.order.domain

import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ValidationException
import java.math.BigDecimal

/**
 * Validated pricing breakdown produced by [PricingCalculator] for a BUY or SELL order.
 */
data class OrderQuote(
    val side: OrderSide,
    val units: Quantity,
    val executedNav: BigDecimal,
    val grossAmount: Money,
    val feeAmount: Money,
    val netAmount: Money,
) {
    val currency: String
        get() = grossAmount.currency

    init {
        units.requirePositive("units")
        if (executedNav.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "Executed NAV price must be strictly positive.",
                details = listOf(ErrorDetail(field = "executedNav", reason = "Must be greater than zero")),
            )
        }
        grossAmount.requirePositive("grossAmount")
        feeAmount.requireNonNegative("feeAmount")
        netAmount.requirePositive("netAmount")
        grossAmount.requireSameCurrency(feeAmount)
        grossAmount.requireSameCurrency(netAmount)

        val expectedNet =
            when (side) {
                OrderSide.BUY -> grossAmount + feeAmount
                OrderSide.SELL -> grossAmount - feeAmount
            }
        if (netAmount != expectedNet) {
            throw ValidationException(
                message = "Order net amount $netAmount does not match expected $expectedNet for side $side.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "netAmount",
                            reason = "Expected $expectedNet for $side order, got $netAmount",
                        ),
                    ),
            )
        }
    }
}
