package com.spiko.fin.order.adapter.`in`.web

import com.spiko.fin.order.application.port.`in`.OrderExecutionResult
import com.spiko.fin.order.application.port.`in`.OrderHistoryItem
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class BuyOrderRequest(
    @field:NotNull(message = "Product ID is required")
    val productId: UUID? = null,
    @field:NotNull(message = "Amount is required")
    @field:DecimalMin(value = MIN_AMOUNT, inclusive = true, message = "Amount must be at least 0.0001")
    @field:Digits(
        integer = MAX_AMOUNT_INTEGER_DIGITS,
        fraction = MAX_AMOUNT_FRACTION_DIGITS,
        message = "Amount must have at most 15 integer digits and 4 fractional digits",
    )
    val amount: BigDecimal? = null,
    @field:Pattern(regexp = "^[A-Za-z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
    val currency: String? = null,
)

data class SellOrderRequest(
    @field:NotNull(message = "Product ID is required")
    val productId: UUID? = null,
    @field:NotNull(message = "Units is required")
    @field:DecimalMin(value = MIN_UNITS, inclusive = true, message = "Units must be at least 0.00000001")
    @field:Digits(
        integer = MAX_UNITS_INTEGER_DIGITS,
        fraction = MAX_UNITS_FRACTION_DIGITS,
        message = "Units must have at most 11 integer digits and 8 fractional digits",
    )
    val units: BigDecimal? = null,
)

data class OrderExecutionResponse(
    val orderId: UUID,
    val side: String,
    val productId: UUID,
    val productCode: String,
    val productName: String,
    val productType: String,
    val units: BigDecimal,
    val executedNav: BigDecimal,
    val grossAmount: BigDecimal,
    val feeAmount: BigDecimal,
    val netAmount: BigDecimal,
    val currency: String,
    val status: String,
    val ledgerTransactionId: UUID?,
    val realizedPnl: BigDecimal?,
    val replayed: Boolean,
    val createdAt: Instant,
) {
    companion object {
        fun from(result: OrderExecutionResult): OrderExecutionResponse =
            OrderExecutionResponse(
                orderId = result.order.id.value,
                side = result.order.side.name,
                productId = result.order.productId.value,
                productCode = result.productCode,
                productName = result.productName,
                productType = result.productType.name,
                units = result.order.units.units,
                executedNav = result.order.executedNav,
                grossAmount = result.order.grossAmount.amount,
                feeAmount = result.order.feeAmount.amount,
                netAmount = result.order.netAmount.amount,
                currency = result.order.currency,
                status = result.order.status.name,
                ledgerTransactionId = result.order.ledgerTransactionId?.value,
                realizedPnl = result.realizedPnl?.amount,
                replayed = result.replayed,
                createdAt = result.order.createdAt,
            )
    }
}

data class OrderHistoryItemResponse(
    val orderId: UUID,
    val side: String,
    val productId: UUID,
    val productCode: String,
    val productName: String,
    val productType: String,
    val units: BigDecimal,
    val executedNav: BigDecimal,
    val grossAmount: BigDecimal,
    val feeAmount: BigDecimal,
    val netAmount: BigDecimal,
    val currency: String,
    val status: String,
    val ledgerTransactionId: UUID?,
    val createdAt: Instant,
) {
    companion object {
        fun from(item: OrderHistoryItem): OrderHistoryItemResponse =
            OrderHistoryItemResponse(
                orderId = item.order.id.value,
                side = item.order.side.name,
                productId = item.order.productId.value,
                productCode = item.productCode,
                productName = item.productName,
                productType = item.productType.name,
                units = item.order.units.units,
                executedNav = item.order.executedNav,
                grossAmount = item.order.grossAmount.amount,
                feeAmount = item.order.feeAmount.amount,
                netAmount = item.order.netAmount.amount,
                currency = item.order.currency,
                status = item.order.status.name,
                ledgerTransactionId = item.order.ledgerTransactionId?.value,
                createdAt = item.order.createdAt,
            )
    }
}

private const val MIN_AMOUNT = "0.0001"
private const val MAX_AMOUNT_INTEGER_DIGITS = 15
private const val MAX_AMOUNT_FRACTION_DIGITS = 4
private const val MIN_UNITS = "0.00000001"
private const val MAX_UNITS_INTEGER_DIGITS = 11
private const val MAX_UNITS_FRACTION_DIGITS = 8
