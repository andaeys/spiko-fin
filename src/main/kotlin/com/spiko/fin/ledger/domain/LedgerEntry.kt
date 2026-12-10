package com.spiko.fin.ledger.domain

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import java.time.Instant
import java.util.UUID

/**
 * Immutable single leg of a double-entry [LedgerTransaction].
 */
data class LedgerEntry(
    val id: UUID,
    val transactionId: LedgerTransactionId,
    val accountId: AccountId,
    val entryType: LedgerEntryType,
    val amount: Money,
    val balanceAfter: Money,
    val createdAt: Instant,
) {
    init {
        amount.requirePositive("amount")
        balanceAfter.requireSameCurrency(amount)
    }
}
