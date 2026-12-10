package com.spiko.fin.account.application.port.`in`

import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal

data class WithdrawCommand(
    val userId: UserId,
    val amount: BigDecimal,
    val currency: String = Money.DEFAULT_CURRENCY,
    val idempotencyKey: String?,
    val description: String? = null,
)

/**
 * Inbound use case for debiting an investor's cash wallet via idempotent double-entry posting.
 */
interface WithdrawUseCase {
    fun withdraw(command: WithdrawCommand): CashTransactionResult
}
