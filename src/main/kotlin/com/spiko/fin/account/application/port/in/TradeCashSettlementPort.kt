package com.spiko.fin.account.application.port.`in`

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId

/**
 * Post-mutation cash account snapshot returned for balanced double-entry ledger recording.
 */
data class SettledCashLeg(
    val accountId: AccountId,
    val balanceAfter: Money,
)

/**
 * Result of settling cash accounts for a buy or sell order.
 * [feeRevenueAccount] is `null` when the executed order fee is zero.
 */
data class TradeCashSettlementResult(
    val userAccount: SettledCashLeg,
    val investmentPoolAccount: SettledCashLeg,
    val feeRevenueAccount: SettledCashLeg?,
)

/**
 * Command to debit an investor's cash wallet and credit system pool/fee accounts for a BUY order.
 */
data class SettleBuyCashCommand(
    val userId: UserId,
    val grossAmount: Money,
    val feeAmount: Money,
) {
    val currency: String
        get() = grossAmount.currency

    val netAmount: Money
        get() = grossAmount + feeAmount

    init {
        grossAmount.requirePositive("grossAmount")
        feeAmount.requireNonNegative("feeAmount")
        grossAmount.requireSameCurrency(feeAmount)
    }
}

/**
 * Command to debit the investment pool and credit investor/fee accounts for a SELL order.
 */
data class SettleSellCashCommand(
    val userId: UserId,
    val grossAmount: Money,
    val feeAmount: Money,
) {
    val currency: String
        get() = grossAmount.currency

    val netAmount: Money
        get() = (grossAmount - feeAmount).requirePositive("netAmount")

    init {
        grossAmount.requirePositive("grossAmount")
        feeAmount.requireNonNegative("feeAmount")
        grossAmount.requireSameCurrency(feeAmount)
        (grossAmount - feeAmount).requirePositive("netAmount")
    }
}

/**
 * Cross-module inbound port allowing `order` execution to settle cash legs using canonical
 * pessimistic row locks without exposing `account` persistence internals.
 */
interface TradeCashSettlementPort {
    fun settleBuy(command: SettleBuyCashCommand): TradeCashSettlementResult

    fun settleSell(command: SettleSellCashCommand): TradeCashSettlementResult
}
