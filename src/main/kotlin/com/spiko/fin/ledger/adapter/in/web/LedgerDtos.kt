package com.spiko.fin.ledger.adapter.`in`.web

import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerEntryDetail
import com.spiko.fin.ledger.domain.ReconciliationReport
import com.spiko.fin.ledger.domain.TransactionImbalance
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class LedgerEntryResponse(
    val entryId: UUID,
    val transactionId: UUID,
    val accountId: UUID,
    val referenceType: String,
    val referenceId: UUID,
    val description: String,
    val entryType: String,
    val amount: BigDecimal,
    val currency: String,
    val balanceAfter: BigDecimal,
    val createdAt: Instant,
) {
    companion object {
        fun from(detail: LedgerEntryDetail): LedgerEntryResponse =
            LedgerEntryResponse(
                entryId = detail.entryId,
                transactionId = detail.transactionId.value,
                accountId = detail.accountId.value,
                referenceType = detail.referenceType.name,
                referenceId = detail.referenceId,
                description = detail.description,
                entryType = detail.entryType.name,
                amount = detail.amount.amount,
                currency = detail.amount.currency,
                balanceAfter = detail.balanceAfter.amount,
                createdAt = detail.createdAt,
            )
    }
}

data class TransactionImbalanceResponse(
    val transactionId: UUID,
    val currency: String,
    val totalDebits: BigDecimal,
    val totalCredits: BigDecimal,
    val discrepancy: BigDecimal,
) {
    companion object {
        fun from(imbalance: TransactionImbalance): TransactionImbalanceResponse =
            TransactionImbalanceResponse(
                transactionId = imbalance.transactionId.value,
                currency = imbalance.currency,
                totalDebits = imbalance.totalDebits.amount,
                totalCredits = imbalance.totalCredits.amount,
                discrepancy = imbalance.discrepancy.amount,
            )
    }
}

data class AccountBalanceDiscrepancyResponse(
    val accountId: UUID,
    val accountType: String,
    val currency: String,
    val recordedBalance: BigDecimal,
    val ledgerBalance: BigDecimal,
    val discrepancy: BigDecimal,
) {
    companion object {
        fun from(discrepancy: AccountBalanceDiscrepancy): AccountBalanceDiscrepancyResponse =
            AccountBalanceDiscrepancyResponse(
                accountId = discrepancy.accountId.value,
                accountType = discrepancy.accountType.name,
                currency = discrepancy.currency,
                recordedBalance = discrepancy.recordedBalance.amount,
                ledgerBalance = discrepancy.ledgerBalance.amount,
                discrepancy = discrepancy.discrepancy.amount,
            )
    }
}

data class ReconciliationResponse(
    val checkedAt: Instant,
    val balanced: Boolean,
    val transactionsChecked: Long,
    val accountsChecked: Long,
    val unbalancedTransactionsCount: Int,
    val accountDiscrepanciesCount: Int,
    val transactionImbalances: List<TransactionImbalanceResponse>,
    val accountDiscrepancies: List<AccountBalanceDiscrepancyResponse>,
) {
    companion object {
        fun from(report: ReconciliationReport): ReconciliationResponse =
            ReconciliationResponse(
                checkedAt = report.checkedAt,
                balanced = report.balanced,
                transactionsChecked = report.transactionsChecked,
                accountsChecked = report.accountsChecked,
                unbalancedTransactionsCount = report.unbalancedTransactionsCount,
                accountDiscrepanciesCount = report.accountDiscrepanciesCount,
                transactionImbalances = report.transactionImbalances.map(TransactionImbalanceResponse::from),
                accountDiscrepancies = report.accountDiscrepancies.map(AccountBalanceDiscrepancyResponse::from),
            )
    }
}
