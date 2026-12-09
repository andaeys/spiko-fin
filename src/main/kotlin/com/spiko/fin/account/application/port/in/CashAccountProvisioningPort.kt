package com.spiko.fin.account.application.port.`in`

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId

/**
 * Snapshot of a newly provisioned investor cash wallet.
 */
data class ProvisionedCashAccount(
    val accountId: AccountId,
    val userId: UserId,
    val currency: String,
    val balance: Money,
)

/**
 * Cross-module inbound contract allowing `auth` registration to atomically provision
 * an investor's initial `USER_CASH` wallet without coupling to `account` persistence internals.
 */
interface CashAccountProvisioningPort {
    fun provisionUserCashAccount(
        userId: UserId,
        currency: String = Money.DEFAULT_CURRENCY,
    ): ProvisionedCashAccount
}
