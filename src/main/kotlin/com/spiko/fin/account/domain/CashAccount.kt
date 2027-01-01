package com.spiko.fin.account.domain

import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import java.math.BigDecimal
import java.time.Instant

/**
 * Immutable cash account aggregate supporting user cash wallets and system control accounts.
 */
data class CashAccount(
    val id: AccountId,
    val userId: UserId?,
    val accountType: LedgerAccountType,
    val balance: Money,
    val status: AccountStatus,
    val version: Long,
    val updatedAt: Instant,
) {
    val currency: String
        get() = balance.currency

    init {
        if (accountType == LedgerAccountType.USER_CASH) {
            if (userId == null) {
                throw ValidationException(
                    message = "User cash account must have a non-null userId.",
                    details = listOf(ErrorDetail(field = "userId", reason = "Required for USER_CASH account")),
                )
            }
            if (balance.isNegative()) {
                throw InvalidAmountException(
                    message = "User cash account balance cannot be negative.",
                    details = listOf(ErrorDetail(field = "balance", reason = "Must be greater than or equal to zero")),
                )
            }
        }
        if (accountType.isSystemAccount && userId != null) {
            throw ValidationException(
                message = "System account must not be bound to a userId.",
                details = listOf(ErrorDetail(field = "userId", reason = "Must be null for system account")),
            )
        }
    }

    fun credit(
        amount: Money,
        now: Instant,
    ): CashAccount {
        requireActiveForMutation(amount)
        val nextBalance = balance + amount
        if (accountType == LedgerAccountType.USER_CASH && nextBalance.amount > MAX_USER_CASH_BALANCE) {
            throw InvalidAmountException(
                message = "User cash account balance cannot exceed ${MAX_USER_CASH_BALANCE.toPlainString()} $currency.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "amount",
                            reason = "Resulting balance exceeds maximum allowed balance",
                        ),
                    ),
            )
        }
        return copy(balance = nextBalance, updatedAt = now)
    }

    fun debit(
        amount: Money,
        now: Instant,
    ): CashAccount {
        requireActiveForMutation(amount)
        if (!accountType.allowsNegativeBalance && balance < amount) {
            throw InsufficientFundsException(
                details =
                    listOf(
                        ErrorDetail(
                            field = "amount",
                            reason = "Requested $amount exceeds available balance $balance",
                        ),
                    ),
            )
        }
        return copy(balance = balance - amount, updatedAt = now)
    }

    private fun requireActiveForMutation(amount: Money) {
        if (status != AccountStatus.ACTIVE) {
            throw AccountFrozenException(
                details = listOf(ErrorDetail(field = "status", reason = "Account '$id' is $status")),
            )
        }
        balance.requireSameCurrency(amount)
        amount.requirePositive("amount")
    }

    companion object {
        val MAX_USER_CASH_BALANCE: BigDecimal = BigDecimal("100000000.0000")

        fun openUserCash(
            userId: UserId,
            currency: String = Money.DEFAULT_CURRENCY,
            now: Instant,
            id: AccountId = AccountId.generate(),
        ): CashAccount =
            CashAccount(
                id = id,
                userId = userId,
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.zero(currency),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = now,
            )
    }
}
