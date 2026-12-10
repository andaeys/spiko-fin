package com.spiko.fin.ledger.adapter.out.persistence

import com.spiko.fin.ledger.domain.LedgerEntry
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Append-only JPA entity mapped to `ledger_entries` (Flyway V2 + V3 immutability triggers).
 */
@Entity
@Table(name = "ledger_entries")
class LedgerEntryJpaEntity(
    id: UUID,
    @Column(name = "transaction_id", nullable = false, updatable = false)
    val transactionId: UUID,
    @Column(name = "account_id", nullable = false, updatable = false)
    val accountId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, updatable = false, length = 10)
    val entryType: LedgerEntryType,
    @Column(name = "amount", nullable = false, updatable = false, precision = 19, scale = 4)
    val amount: BigDecimal,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "balance_after", nullable = false, updatable = false, precision = 19, scale = 4)
    val balanceAfter: BigDecimal,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    companion object {
        fun fromDomain(
            entry: LedgerEntry,
            isNew: Boolean = true,
        ): LedgerEntryJpaEntity =
            LedgerEntryJpaEntity(
                id = entry.id,
                transactionId = entry.transactionId.value,
                accountId = entry.accountId.value,
                entryType = entry.entryType,
                amount = entry.amount.amount,
                currency = entry.amount.currency,
                balanceAfter = entry.balanceAfter.amount,
                createdAt = entry.createdAt,
                isNewRecord = isNew,
            )
    }
}
