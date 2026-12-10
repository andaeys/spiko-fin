package com.spiko.fin.account.application.port.`in`

import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal
import java.time.Instant

data class DepositCommand(
    val userId: UserId,
    val amount: BigDecimal,
    val currency: String = Money.DEFAULT_CURRENCY,
    val idempotencyKey: String?,
    val description: String? = null,
)

data class CashTransactionResult(
    val transactionId: LedgerTransactionId,
    val accountId: AccountId,
    val operationType: LedgerReferenceType,
    val amount: Money,
    val balanceAfter: Money,
    val createdAt: Instant,
    val replayed: Boolean,
)

/**
 * Inbound use case for crediting an investor's cash wallet via idempotent double-entry posting.
 */
interface DepositUseCase {
    fun deposit(command: DepositCommand): CashTransactionResult
}
