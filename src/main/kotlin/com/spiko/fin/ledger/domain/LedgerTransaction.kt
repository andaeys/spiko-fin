package com.spiko.fin.ledger.domain

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.LedgerImbalanceException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import java.time.Instant
import java.util.UUID

/**
 * Unassigned leg payload used to construct a balanced [LedgerTransaction].
 */
data class LedgerEntryDraft(
    val accountId: AccountId,
    val entryType: LedgerEntryType,
    val amount: Money,
    val balanceAfter: Money,
)

/**
 * Immutable balanced double-entry ledger transaction aggregate.
 */
data class LedgerTransaction(
    val id: LedgerTransactionId,
    val referenceType: LedgerReferenceType,
    val referenceId: UUID,
    val description: String,
    val entries: List<LedgerEntry>,
    val createdAt: Instant,
) {
    val currency: String
        get() = entries.first().amount.currency

    init {
        validateDescription()
        validateEntries()
        validateBalance()
    }

    fun totalDebits(): Money = sumEntriesOfType(LedgerEntryType.DEBIT)

    fun totalCredits(): Money = sumEntriesOfType(LedgerEntryType.CREDIT)

    private fun sumEntriesOfType(entryType: LedgerEntryType): Money =
        entries
            .asSequence()
            .filter { it.entryType == entryType }
            .fold(Money.zero(currency)) { acc, entry -> acc + entry.amount }

    private fun validateDescription() {
        if (description.isBlank()) {
            throw ValidationException(
                message = "Ledger transaction description must not be blank.",
                details = listOf(ErrorDetail(field = "description", reason = "Must not be blank")),
            )
        }
        if (description.length > MAX_DESCRIPTION_LENGTH) {
            throw ValidationException(
                message = "Ledger transaction description must not exceed $MAX_DESCRIPTION_LENGTH characters.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "description",
                            reason = "Length must be at most $MAX_DESCRIPTION_LENGTH characters",
                        ),
                    ),
            )
        }
    }

    private fun validateEntries() {
        if (entries.size < MIN_ENTRIES) {
            throw LedgerImbalanceException(
                message = "Ledger transaction '$id' requires at least $MIN_ENTRIES entries, got ${entries.size}.",
            )
        }
        if (entries.any { it.transactionId != id }) {
            throw LedgerImbalanceException(
                message = "All ledger entries must reference transaction '$id'.",
            )
        }
        val anchorAmount = entries.first().amount
        entries.forEach { anchorAmount.requireSameCurrency(it.amount) }
    }

    private fun validateBalance() {
        val hasDebit = entries.any { it.entryType == LedgerEntryType.DEBIT }
        val hasCredit = entries.any { it.entryType == LedgerEntryType.CREDIT }
        if (!hasDebit || !hasCredit) {
            throw LedgerImbalanceException(
                message = "Ledger transaction '$id' must contain at least one DEBIT and one CREDIT entry.",
            )
        }
        val debits = totalDebits()
        val credits = totalCredits()
        if (debits != credits) {
            throw LedgerImbalanceException(
                message = "Ledger transaction '$id' is unbalanced: total debits ($debits) != total credits ($credits).",
            )
        }
    }

    companion object {
        const val MAX_DESCRIPTION_LENGTH = 500
        const val MIN_ENTRIES = 2

        @Suppress("LongParameterList")
        fun create(
            referenceType: LedgerReferenceType,
            referenceId: UUID,
            description: String,
            entries: List<LedgerEntryDraft>,
            createdAt: Instant,
            id: LedgerTransactionId = LedgerTransactionId.generate(),
        ): LedgerTransaction {
            val materializedEntries =
                entries.map { draft ->
                    LedgerEntry(
                        id = UuidV7.next(),
                        transactionId = id,
                        accountId = draft.accountId,
                        entryType = draft.entryType,
                        amount = draft.amount,
                        balanceAfter = draft.balanceAfter,
                        createdAt = createdAt,
                    )
                }
            return LedgerTransaction(
                id = id,
                referenceType = referenceType,
                referenceId = referenceId,
                description = description,
                entries = materializedEntries,
                createdAt = createdAt,
            )
        }
    }
}
