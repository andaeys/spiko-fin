package com.spiko.fin.unit.account

import com.spiko.fin.account.application.port.`in`.SettleBuyCashCommand
import com.spiko.fin.account.application.port.`in`.SettleSellCashCommand
import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.account.application.service.CashTradeSettlementService
import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CanonicalLockOrder
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("CashTradeSettlementService Unit Tests")
class CashTradeSettlementServiceTest {
    private val cashAccountRepositoryPort = mockk<CashAccountRepositoryPort>()
    private val fixedInstant = Instant.parse("2027-01-01T02:00:00Z")
    private val clockProvider = mockk<ClockProvider> { every { now() } returns fixedInstant }

    private val service = CashTradeSettlementService(cashAccountRepositoryPort, clockProvider)

    private val userId = UserId(UUID.fromString("019a7c2b-0000-7000-8000-000000000010"))
    private val userAccountId = AccountId(UUID.fromString("019a7c2b-0000-7000-8000-000000000099"))
    private val poolAccountId = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000002"))
    private val feeAccountId = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000003"))

    @Test
    fun `settleBuy locks 3 accounts in canonical UUID ASC order and debits user net amount`() {
        val userAccount = userCash(balance = "1000.0000")
        val poolAccount = systemAccount(poolAccountId, LedgerAccountType.SYSTEM_INVESTMENT_POOL, "0.0000")
        val feeAccount = systemAccount(feeAccountId, LedgerAccountType.SYSTEM_FEE_REVENUE, "0.0000")
        val lockOrderSlot = slot<List<AccountId>>()
        val savedAccounts = mutableListOf<CashAccount>()

        stubAccountResolution(includeFee = true)
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(capture(lockOrderSlot)) } returns
            linkedMapOf(
                poolAccountId to poolAccount,
                feeAccountId to feeAccount,
                userAccountId to userAccount,
            )
        every { cashAccountRepositoryPort.save(capture(savedAccounts)) } answers { firstArg() }

        val result =
            service.settleBuy(
                SettleBuyCashCommand(
                    userId = userId,
                    grossAmount = Money.of("500.0000"),
                    feeAmount = Money.of("1.2500"),
                ),
            )

        val expectedOrder = CanonicalLockOrder.orderAccountIds(listOf(userAccountId, poolAccountId, feeAccountId))
        assertThat(lockOrderSlot.captured).containsExactlyElementsOf(expectedOrder)
        assertThat(savedAccounts.map { it.id }).containsExactlyElementsOf(expectedOrder)

        assertThat(result.userAccount.balanceAfter).isEqualTo(Money.of("498.7500"))
        assertThat(result.investmentPoolAccount.balanceAfter).isEqualTo(Money.of("500.0000"))
        assertThat(result.feeRevenueAccount?.balanceAfter).isEqualTo(Money.of("1.2500"))
    }

    @Test
    fun `settleBuy with zero fee locks only 2 accounts and omits fee revenue account`() {
        val userAccount = userCash(balance = "1000.0000")
        val poolAccount = systemAccount(poolAccountId, LedgerAccountType.SYSTEM_INVESTMENT_POOL, "0.0000")
        val lockOrderSlot = slot<List<AccountId>>()

        stubAccountResolution(includeFee = false)
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(capture(lockOrderSlot)) } returns
            linkedMapOf(poolAccountId to poolAccount, userAccountId to userAccount)
        every { cashAccountRepositoryPort.save(any()) } answers { firstArg() }

        val result =
            service.settleBuy(
                SettleBuyCashCommand(
                    userId = userId,
                    grossAmount = Money.of("200.0000"),
                    feeAmount = Money.zero(),
                ),
            )

        assertThat(lockOrderSlot.captured).containsExactly(poolAccountId, userAccountId)
        assertThat(result.userAccount.balanceAfter).isEqualTo(Money.of("800.0000"))
        assertThat(result.investmentPoolAccount.balanceAfter).isEqualTo(Money.of("200.0000"))
        assertThat(result.feeRevenueAccount).isNull()
        verify(exactly = 0) {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_FEE_REVENUE, "USD")
        }
    }

    @Test
    fun `settleSell debits pool gross amount and credits user net plus fee revenue`() {
        val userAccount = userCash(balance = "100.0000")
        val poolAccount = systemAccount(poolAccountId, LedgerAccountType.SYSTEM_INVESTMENT_POOL, "500.0000")
        val feeAccount = systemAccount(feeAccountId, LedgerAccountType.SYSTEM_FEE_REVENUE, "1.0000")

        stubAccountResolution(includeFee = true)
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(any()) } returns
            linkedMapOf(
                poolAccountId to poolAccount,
                feeAccountId to feeAccount,
                userAccountId to userAccount,
            )
        every { cashAccountRepositoryPort.save(any()) } answers { firstArg() }

        val result =
            service.settleSell(
                SettleSellCashCommand(
                    userId = userId,
                    grossAmount = Money.of("600.0000"),
                    feeAmount = Money.of("1.5000"),
                ),
            )

        assertThat(result.investmentPoolAccount.balanceAfter).isEqualTo(Money.of("-100.0000"))
        assertThat(result.userAccount.balanceAfter).isEqualTo(Money.of("698.5000"))
        assertThat(result.feeRevenueAccount?.balanceAfter).isEqualTo(Money.of("2.5000"))
    }

    @Test
    fun `settleBuy rejects insufficient user funds without locking system accounts and rejects frozen account`() {
        stubAccountResolution(includeFee = true, userBalanceSnapshot = "50.0000")

        assertThatThrownBy {
            service.settleBuy(
                SettleBuyCashCommand(userId, Money.of("100.0000"), Money.of("0.2500")),
            )
        }.isInstanceOf(InsufficientFundsException::class.java)
        verify(exactly = 0) { cashAccountRepositoryPort.findAllByIdsForUpdate(any()) }

        stubAccountResolution(includeFee = true, userBalanceSnapshot = "500.0000")
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(any()) } returns
            linkedMapOf(
                poolAccountId to systemAccount(poolAccountId, LedgerAccountType.SYSTEM_INVESTMENT_POOL, "0.0000"),
                feeAccountId to systemAccount(feeAccountId, LedgerAccountType.SYSTEM_FEE_REVENUE, "0.0000"),
                userAccountId to userCash(balance = "500.0000", status = AccountStatus.FROZEN),
            )

        assertThatThrownBy {
            service.settleBuy(
                SettleBuyCashCommand(userId, Money.of("100.0000"), Money.of("0.2500")),
            )
        }.isInstanceOf(AccountFrozenException::class.java)
    }

    @Test
    fun `missing user or system accounts throw ResourceNotFoundException`() {
        every { cashAccountRepositoryPort.findBalanceByUserIdAndCurrency(userId, "USD") } returns null
        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns null

        assertThatThrownBy {
            service.settleBuy(SettleBuyCashCommand(userId, Money.of("100.0000"), Money.zero()))
        }.isInstanceOf(ResourceNotFoundException::class.java)

        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns userAccountId
        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_INVESTMENT_POOL, "USD")
        } returns null

        assertThatThrownBy {
            service.settleSell(SettleSellCashCommand(userId, Money.of("100.0000"), Money.zero()))
        }.isInstanceOf(ResourceNotFoundException::class.java)

        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_INVESTMENT_POOL, "USD")
        } returns poolAccountId
        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_FEE_REVENUE, "USD")
        } returns null

        assertThatThrownBy {
            service.settleBuy(SettleBuyCashCommand(userId, Money.of("100.0000"), Money.of("1.0000")))
        }.isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `command invariants enforce positive net and matching currencies`() {
        assertThatThrownBy {
            SettleBuyCashCommand(userId, Money.of("100.0000", "USD"), Money.of("1.0000", "EUR"))
        }.isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy {
            SettleSellCashCommand(userId, Money.of("10.0000", "USD"), Money.of("10.0000", "USD"))
        }.isInstanceOf(InvalidAmountException::class.java)
    }

    private fun stubAccountResolution(
        includeFee: Boolean,
        userBalanceSnapshot: String = "1000.0000",
    ) {
        every { cashAccountRepositoryPort.findBalanceByUserIdAndCurrency(userId, "USD") } returns
            Money.of(userBalanceSnapshot, "USD")
        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns userAccountId
        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_INVESTMENT_POOL, "USD")
        } returns poolAccountId
        if (includeFee) {
            every {
                cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_FEE_REVENUE, "USD")
            } returns feeAccountId
        }
    }

    private fun userCash(
        balance: String,
        status: AccountStatus = AccountStatus.ACTIVE,
    ) = CashAccount(
        id = userAccountId,
        userId = userId,
        accountType = LedgerAccountType.USER_CASH,
        balance = Money.of(balance, "USD"),
        status = status,
        version = 0L,
        updatedAt = fixedInstant,
    )

    private fun systemAccount(
        id: AccountId,
        type: LedgerAccountType,
        balance: String,
    ) = CashAccount(
        id = id,
        userId = null,
        accountType = type,
        balance = Money.of(balance, "USD"),
        status = AccountStatus.ACTIVE,
        version = 0L,
        updatedAt = fixedInstant,
    )
}
