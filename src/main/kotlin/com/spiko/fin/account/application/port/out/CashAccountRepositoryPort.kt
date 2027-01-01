package com.spiko.fin.account.application.port.out

import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId

/**
 * Outbound persistence port for cash accounts and canonical `FOR UPDATE` locking.
 */
interface CashAccountRepositoryPort {
    fun createNew(account: CashAccount): CashAccount

    fun save(account: CashAccount): CashAccount

    fun findByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): CashAccount?

    fun findBalanceByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): Money?

    fun findIdByUserIdAndCurrency(
        userId: UserId,
        currency: String,
    ): AccountId?

    fun findSystemAccountId(
        accountType: LedgerAccountType,
        currency: String,
    ): AccountId?

    fun findAllByIdsForUpdate(orderedIds: List<AccountId>): Map<AccountId, CashAccount>
}
