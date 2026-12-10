package com.spiko.fin.ledger.application.port.out

import com.spiko.fin.ledger.application.port.`in`.LedgerEntryPage
import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.ledger.domain.TransactionImbalance
import com.spiko.fin.shared.domain.UserId

/**
 * Outbound persistence port for append-only double-entry ledger postings, queries, and reconciliation.
 */
interface LedgerRepositoryPort {
    fun save(transaction: LedgerTransaction): LedgerTransaction

    fun findUserLedgerEntries(
        userId: UserId,
        currency: String,
        page: Int,
        size: Int,
    ): LedgerEntryPage

    fun countTransactions(): Long

    fun countAccounts(): Long

    fun findUnbalancedTransactions(): List<TransactionImbalance>

    fun findAccountBalanceDiscrepancies(): List<AccountBalanceDiscrepancy>
}
