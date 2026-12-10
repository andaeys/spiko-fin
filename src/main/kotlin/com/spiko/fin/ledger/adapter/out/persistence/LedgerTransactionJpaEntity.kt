package com.spiko.fin.ledger.adapter.out.persistence

import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Append-only JPA entity mapped to `ledger_transactions` (Flyway V2 + V3 immutability triggers).
 */
@Entity
@Table(name = "ledger_transactions")
class LedgerTransactionJpaEntity(
    id: UUID,
    @Enumerated(EnumType.STRING)
    @Column(name = "reference_type", nullable = false, updatable = false, length = 32)
    val referenceType: LedgerReferenceType,
    @Column(name = "reference_id", nullable = false, updatable = false)
    val referenceId: UUID,
    @Column(name = "description", nullable = false, updatable = false, length = 500)
    val description: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    companion object {
        fun fromDomain(
            transaction: LedgerTransaction,
            isNew: Boolean = true,
        ): LedgerTransactionJpaEntity =
            LedgerTransactionJpaEntity(
                id = transaction.id.value,
                referenceType = transaction.referenceType,
                referenceId = transaction.referenceId,
                description = transaction.description,
                createdAt = transaction.createdAt,
                isNewRecord = isNew,
            )
    }
}
