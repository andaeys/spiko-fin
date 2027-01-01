package com.spiko.fin.order.domain

import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal
import java.time.Instant

/**
 * Immutable investment order aggregate mapped to `investment_orders` (Flyway V5).
 */
data class InvestmentOrder(
    val id: OrderId,
    val userId: UserId,
    val productId: ProductId,
    val side: OrderSide,
    val units: Quantity,
    val executedNav: BigDecimal,
    val grossAmount: Money,
    val feeAmount: Money,
    val netAmount: Money,
    val status: OrderStatus,
    val ledgerTransactionId: LedgerTransactionId?,
    val createdAt: Instant,
) {
    val currency: String
        get() = grossAmount.currency

    init {
        OrderQuote(side, units, executedNav, grossAmount, feeAmount, netAmount)
    }

    companion object {
        @Suppress("LongParameterList")
        fun executed(
            id: OrderId,
            userId: UserId,
            productId: ProductId,
            quote: OrderQuote,
            ledgerTransactionId: LedgerTransactionId,
            createdAt: Instant,
        ): InvestmentOrder =
            InvestmentOrder(
                id = id,
                userId = userId,
                productId = productId,
                side = quote.side,
                units = quote.units,
                executedNav = quote.executedNav,
                grossAmount = quote.grossAmount,
                feeAmount = quote.feeAmount,
                netAmount = quote.netAmount,
                status = OrderStatus.EXECUTED,
                ledgerTransactionId = ledgerTransactionId,
                createdAt = createdAt,
            )
    }
}
