package com.spiko.fin.account.application.service

import com.spiko.fin.account.application.port.`in`.SettleBuyCashCommand
import com.spiko.fin.account.application.port.`in`.SettleSellCashCommand
import com.spiko.fin.account.application.port.`in`.SettledCashLeg
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementPort
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementResult
import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CanonicalLockOrder
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Settles BUY and SELL cash legs atomically inside a caller-managed transaction using
 * scalar ID resolution and canonical ascending `FOR UPDATE` locking.
 */
@Service
class CashTradeSettlementService(
    private val cashAccountRepositoryPort: CashAccountRepositoryPort,
    private val clockProvider: ClockProvider,
) : TradeCashSettlementPort {
    @Observed(name = "spiko.account.settle-buy")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun settleBuy(command: SettleBuyCashCommand): TradeCashSettlementResult =
        settle(
            SettlementSpec(
                userId = command.userId,
                currency = command.currency,
                grossAmount = command.grossAmount,
                feeAmount = command.feeAmount,
                netAmount = command.netAmount,
                side = TradeSide.BUY,
            ),
        )

    @Observed(name = "spiko.account.settle-sell")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun settleSell(command: SettleSellCashCommand): TradeCashSettlementResult =
        settle(
            SettlementSpec(
                userId = command.userId,
                currency = command.currency,
                grossAmount = command.grossAmount,
                feeAmount = command.feeAmount,
                netAmount = command.netAmount,
                side = TradeSide.SELL,
            ),
        )

    private fun settle(spec: SettlementSpec): TradeCashSettlementResult {
        if (spec.side == TradeSide.BUY) {
            fastFailIfInsufficientFunds(spec.userId, spec.currency, spec.netAmount)
        }
        val ids = resolveAccountIds(spec.userId, spec.currency, includeFeeAccount = spec.feeAmount.isPositive())
        val orderedIds =
            CanonicalLockOrder.orderAccountIds(
                listOfNotNull(ids.userAccountId, ids.poolAccountId, ids.feeAccountId),
            )
        val lockedAccounts = cashAccountRepositoryPort.findAllByIdsForUpdate(orderedIds)

        val userAccount = requireLocked(lockedAccounts, ids.userAccountId, "Cash account")
        val poolAccount = requireLocked(lockedAccounts, ids.poolAccountId, "System investment pool account")
        val feeAccount = ids.feeAccountId?.let { requireLocked(lockedAccounts, it, "System fee revenue account") }

        val now = clockProvider.now()
        val updatedById = LinkedHashMap<AccountId, CashAccount>(orderedIds.size)
        when (spec.side) {
            TradeSide.BUY -> {
                updatedById[userAccount.id] = userAccount.debit(spec.netAmount, now)
                updatedById[poolAccount.id] = poolAccount.credit(spec.grossAmount, now)
            }

            TradeSide.SELL -> {
                updatedById[poolAccount.id] = poolAccount.debit(spec.grossAmount, now)
                updatedById[userAccount.id] = userAccount.credit(spec.netAmount, now)
            }
        }
        if (feeAccount != null && spec.feeAmount.isPositive()) {
            updatedById[feeAccount.id] = feeAccount.credit(spec.feeAmount, now)
        }

        val savedById =
            orderedIds.associateWith { accountId ->
                val toSave = checkNotNull(updatedById[accountId]) { "Missing updated account for id '$accountId'." }
                cashAccountRepositoryPort.save(toSave)
            }

        val savedUser = checkNotNull(savedById[ids.userAccountId])
        val savedPool = checkNotNull(savedById[ids.poolAccountId])
        val savedFee = ids.feeAccountId?.let { checkNotNull(savedById[it]) }

        return TradeCashSettlementResult(
            userAccount = SettledCashLeg(savedUser.id, savedUser.balance),
            investmentPoolAccount = SettledCashLeg(savedPool.id, savedPool.balance),
            feeRevenueAccount = savedFee?.let { SettledCashLeg(it.id, it.balance) },
        )
    }

    private fun fastFailIfInsufficientFunds(
        userId: UserId,
        currency: String,
        requiredNet: Money,
    ) {
        val availableBalance = cashAccountRepositoryPort.findBalanceByUserIdAndCurrency(userId, currency) ?: return
        if (availableBalance < requiredNet) {
            throw InsufficientFundsException(
                details =
                    listOf(
                        ErrorDetail(
                            field = "amount",
                            reason = "Requested $requiredNet exceeds available balance $availableBalance",
                        ),
                    ),
            )
        }
    }

    private fun resolveAccountIds(
        userId: UserId,
        currency: String,
        includeFeeAccount: Boolean,
    ): SettlementAccountIds {
        val userAccountId =
            requireAccountId(
                cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, currency),
                "Cash account not found for currency '$currency'.",
            )
        val poolAccountId =
            requireAccountId(
                cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_INVESTMENT_POOL, currency),
                "System investment pool account not found for currency '$currency'.",
            )
        val feeAccountId =
            if (includeFeeAccount) {
                requireAccountId(
                    cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_FEE_REVENUE, currency),
                    "System fee revenue account not found for currency '$currency'.",
                )
            } else {
                null
            }
        return SettlementAccountIds(userAccountId, poolAccountId, feeAccountId)
    }

    private fun requireAccountId(
        accountId: AccountId?,
        message: String,
    ): AccountId = accountId ?: throw ResourceNotFoundException(message)

    private fun requireLocked(
        lockedAccounts: Map<AccountId, CashAccount>,
        accountId: AccountId,
        label: String,
    ): CashAccount = lockedAccounts[accountId] ?: throw ResourceNotFoundException("$label '$accountId' not found.")

    private enum class TradeSide {
        BUY,
        SELL,
    }

    private data class SettlementSpec(
        val userId: UserId,
        val currency: String,
        val grossAmount: Money,
        val feeAmount: Money,
        val netAmount: Money,
        val side: TradeSide,
    )

    private data class SettlementAccountIds(
        val userAccountId: AccountId,
        val poolAccountId: AccountId,
        val feeAccountId: AccountId?,
    )
}
