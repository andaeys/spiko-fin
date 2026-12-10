package com.spiko.fin.account.adapter.out.persistence

import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * JPA entity mapped to the `cash_accounts` table (Flyway V2).
 */
@Entity
@Table(name = "cash_accounts")
class CashAccountJpaEntity(
    id: UUID,
    @Column(name = "user_id", nullable = true, updatable = false)
    val userId: UUID?,
    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false, length = 40)
    val accountType: LedgerAccountType,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "balance", nullable = false, precision = 19, scale = 4)
    var balance: BigDecimal,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: AccountStatus,
    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0L,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    fun toDomain(): CashAccount =
        CashAccount(
            id = AccountId(id),
            userId = userId?.let(::UserId),
            accountType = accountType,
            balance = Money.of(balance, currency),
            status = status,
            version = version,
            updatedAt = updatedAt,
        )

    companion object {
        fun fromDomain(
            account: CashAccount,
            isNew: Boolean = true,
        ): CashAccountJpaEntity =
            CashAccountJpaEntity(
                id = account.id.value,
                userId = account.userId?.value,
                accountType = account.accountType,
                currency = account.currency,
                balance = account.balance.amount,
                status = account.status,
                version = account.version,
                updatedAt = account.updatedAt,
                isNewRecord = isNew,
            )
    }
}
