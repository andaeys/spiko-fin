package com.spiko.fin.account.adapter.out.persistence

import com.spiko.fin.ledger.domain.LedgerAccountType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.UUID

interface CashAccountJpaRepository : JpaRepository<CashAccountJpaEntity, UUID> {
    fun findByUserIdAndAccountTypeAndCurrency(
        userId: UUID,
        accountType: LedgerAccountType,
        currency: String,
    ): CashAccountJpaEntity?

    @Query(
        "SELECT a.balance FROM CashAccountJpaEntity a " +
            "WHERE a.userId = :userId AND a.accountType = :accountType AND a.currency = :currency",
    )
    fun findBalanceByUserIdAndAccountTypeAndCurrency(
        @Param("userId") userId: UUID,
        @Param("accountType") accountType: LedgerAccountType,
        @Param("currency") currency: String,
    ): BigDecimal?

    @Query(
        "SELECT a.id FROM CashAccountJpaEntity a " +
            "WHERE a.userId = :userId AND a.accountType = :accountType AND a.currency = :currency",
    )
    fun findIdByUserIdAndAccountTypeAndCurrency(
        @Param("userId") userId: UUID,
        @Param("accountType") accountType: LedgerAccountType,
        @Param("currency") currency: String,
    ): UUID?

    @Query(
        "SELECT a.id FROM CashAccountJpaEntity a " +
            "WHERE a.userId IS NULL AND a.accountType = :accountType AND a.currency = :currency",
    )
    fun findSystemAccountId(
        @Param("accountType") accountType: LedgerAccountType,
        @Param("currency") currency: String,
    ): UUID?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM CashAccountJpaEntity a WHERE a.id IN :ids ORDER BY a.id ASC")
    fun findAllByIdInOrderByIdAscForUpdate(
        @Param("ids") ids: Collection<UUID>,
    ): List<CashAccountJpaEntity>
}
