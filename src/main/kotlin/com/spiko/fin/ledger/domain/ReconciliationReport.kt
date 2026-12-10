package com.spiko.fin.ledger.domain

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import java.time.Instant

/**
 * Per-transaction debit/credit imbalance detected during ledger reconciliation.
 */
data class TransactionImbalance(
    val transactionId: LedgerTransactionId,
    val currency: String,
    val totalDebits: Money,
    val totalCredits: Money,
    val discrepancy: Money,
)

/**
 * Discrepancy between an account's cached balance column and the net sum of its posted ledger entries.
 */
data class AccountBalanceDiscrepancy(
    val accountId: AccountId,
    val accountType: LedgerAccountType,
    val currency: String,
    val recordedBalance: Money,
    val ledgerBalance: Money,
    val discrepancy: Money,
)

/**
 * Full-system double-entry reconciliation summary across all posted transactions and cash accounts.
 */
data class ReconciliationReport(
    val checkedAt: Instant,
    val transactionsChecked: Long,
    val accountsChecked: Long,
    val transactionImbalances: List<TransactionImbalance>,
    val accountDiscrepancies: List<AccountBalanceDiscrepancy>,
) {
    val balanced: Boolean
        get() = transactionImbalances.isEmpty() && accountDiscrepancies.isEmpty()

    val unbalancedTransactionsCount: Int
        get() = transactionImbalances.size

    val accountDiscrepanciesCount: Int
        get() = accountDiscrepancies.size
}
