package com.spiko.fin.ledger.domain

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import java.time.Instant
import java.util.UUID

/**
 * Enriched read-model view of a ledger entry joined with its parent transaction metadata.
 */
data class LedgerEntryDetail(
    val entryId: UUID,
    val transactionId: LedgerTransactionId,
    val accountId: AccountId,
    val referenceType: LedgerReferenceType,
    val referenceId: UUID,
    val description: String,
    val entryType: LedgerEntryType,
    val amount: Money,
    val balanceAfter: Money,
    val createdAt: Instant,
)
