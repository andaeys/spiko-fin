package com.spiko.fin.account.application.port.`in`

import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId

/**
 * Inbound use case for retrieving the authenticated investor's cash wallet balance.
 */
interface GetAccountBalanceUseCase {
    fun getUserCashAccount(
        userId: UserId,
        currency: String = Money.DEFAULT_CURRENCY,
    ): CashAccount
}
