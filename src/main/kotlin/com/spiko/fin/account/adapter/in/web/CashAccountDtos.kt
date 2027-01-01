package com.spiko.fin.account.adapter.`in`.web

import com.spiko.fin.account.application.port.`in`.CashTransactionResult
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.shared.domain.Money
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class CashMutationRequest(
    @field:NotNull(message = "Amount is required")
    @field:DecimalMin(value = "0.0001", inclusive = true, message = "Amount must be at least 0.0001")
    @field:DecimalMax(
        value = MAX_SINGLE_MUTATION_AMOUNT,
        inclusive = true,
        message = "Amount must not exceed 10000000.0000",
    )
    @field:Digits(
        integer = MAX_AMOUNT_INTEGER_DIGITS,
        fraction = MAX_AMOUNT_FRACTION_DIGITS,
        message = "Amount must have at most 15 integer digits and 4 fractional digits",
    )
    val amount: BigDecimal? = null,
    @field:Pattern(regexp = "^[A-Za-z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
    val currency: String = Money.DEFAULT_CURRENCY,
    @field:Size(max = MAX_DESCRIPTION_LENGTH, message = "Description must not exceed 500 characters")
    val description: String? = null,
) {
    companion object {
        private const val MAX_SINGLE_MUTATION_AMOUNT = "10000000.0000"
        private const val MAX_AMOUNT_INTEGER_DIGITS = 15
        private const val MAX_AMOUNT_FRACTION_DIGITS = 4
        private const val MAX_DESCRIPTION_LENGTH = 500
    }
}

data class CashAccountResponse(
    val accountId: UUID,
    val userId: UUID,
    val accountType: String,
    val currency: String,
    val balance: BigDecimal,
    val status: String,
    val updatedAt: Instant,
) {
    companion object {
        fun from(account: CashAccount): CashAccountResponse =
            CashAccountResponse(
                accountId = account.id.value,
                userId = checkNotNull(account.userId) { "User cash account must have a userId." }.value,
                accountType = account.accountType.name,
                currency = account.currency,
                balance = account.balance.amount,
                status = account.status.name,
                updatedAt = account.updatedAt,
            )
    }
}

data class CashTransactionResponse(
    val transactionId: UUID,
    val accountId: UUID,
    val operationType: String,
    val amount: BigDecimal,
    val currency: String,
    val balanceAfter: BigDecimal,
    val createdAt: Instant,
    val replayed: Boolean,
) {
    companion object {
        fun from(result: CashTransactionResult): CashTransactionResponse =
            CashTransactionResponse(
                transactionId = result.transactionId.value,
                accountId = result.accountId.value,
                operationType = result.operationType.name,
                amount = result.amount.amount,
                currency = result.amount.currency,
                balanceAfter = result.balanceAfter.amount,
                createdAt = result.createdAt,
                replayed = result.replayed,
            )
    }
}
