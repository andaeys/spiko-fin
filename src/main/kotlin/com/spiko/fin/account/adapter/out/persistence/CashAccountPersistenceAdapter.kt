package com.spiko.fin.account.adapter.out.persistence

import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PostgresLockTimeout
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component

@Component
class CashAccountPersistenceAdapter(
    private val cashAccountJpaRepository: CashAccountJpaRepository,
) : CashAccountRepositoryPort {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    override fun createNew(account: CashAccount): CashAccount {
        // Flush pending JPA inserts (such as UserJpaEntity during registration) before inserting
        // the cash_accounts row that references users.id via foreign key.
        entityManager.flush()
        return cashAccountJpaRepository.save(CashAccountJpaEntity.fromDomain(account, isNew = true)).toDomain()
    }

    override fun save(account: CashAccount): CashAccount =
        cashAccountJpaRepository.save(CashAccountJpaEntity.fromDomain(account, isNew = false)).toDomain()

    override fun findByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): CashAccount? =
        cashAccountJpaRepository
            .findByUserIdAndAccountTypeAndCurrency(
                userId = userId.value,
                accountType = LedgerAccountType.USER_CASH,
                currency = currency,
            )?.toDomain()

    override fun findBalanceByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): Money? =
        cashAccountJpaRepository
            .findBalanceByUserIdAndAccountTypeAndCurrency(
                userId = userId.value,
                accountType = LedgerAccountType.USER_CASH,
                currency = currency,
            )?.let { Money.of(it, currency) }

    override fun findIdByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): AccountId? =
        cashAccountJpaRepository
            .findIdByUserIdAndAccountTypeAndCurrency(
                userId = userId.value,
                accountType = LedgerAccountType.USER_CASH,
                currency = currency,
            )?.let(::AccountId)

    override fun findSystemAccountId(
        accountType: LedgerAccountType,
        currency: String,
    ): AccountId? =
        cashAccountJpaRepository
            .findSystemAccountId(
                accountType = accountType,
                currency = currency,
            )?.let(::AccountId)

    override fun findAllByIdsForUpdate(orderedIds: List<AccountId>): Map<AccountId, CashAccount> {
        if (orderedIds.isEmpty()) {
            return emptyMap()
        }
        PostgresLockTimeout.apply(entityManager)
        val entities = cashAccountJpaRepository.findAllByIdInOrderByIdAscForUpdate(orderedIds.map { it.value })
        val locked = LinkedHashMap<AccountId, CashAccount>(entities.size)
        for (entity in entities) {
            val domain = entity.toDomain()
            locked[domain.id] = domain
        }
        return locked
    }
}
