package com.spiko.fin.unit.account

import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

@DisplayName("CashAccount Domain Tests")
class CashAccountDomainTest {
    private val userId = UserId.generate()
    private val accountId = AccountId.generate()
    private val createdAt = Instant.parse("2026-12-10T06:00:00Z")
    private val updatedAt = Instant.parse("2026-12-10T06:05:00Z")

    @Test
    fun `openUserCash creates active zero-balance USER_CASH account with normalized currency`() {
        val account =
            CashAccount.openUserCash(
                userId = userId,
                currency = " usd ",
                now = createdAt,
                id = accountId,
            )

        assertThat(account.id).isEqualTo(accountId)
        assertThat(account.userId).isEqualTo(userId)
        assertThat(account.accountType).isEqualTo(LedgerAccountType.USER_CASH)
        assertThat(account.balance).isEqualTo(Money.zero("USD"))
        assertThat(account.currency).isEqualTo("USD")
        assertThat(account.status).isEqualTo(AccountStatus.ACTIVE)
        assertThat(account.version).isEqualTo(0L)
        assertThat(account.updatedAt).isEqualTo(createdAt)
    }

    @Test
    fun `constructor enforces userId and non-negative balance invariants for USER_CASH and system accounts`() {
        assertThatThrownBy {
            CashAccount(
                id = accountId,
                userId = null,
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.zero("USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )
        }.isInstanceOf(ValidationException::class.java)

        assertThatThrownBy {
            CashAccount(
                id = accountId,
                userId = userId,
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.of(BigDecimal("-1.0000"), "USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            CashAccount(
                id = accountId,
                userId = userId,
                accountType = LedgerAccountType.SYSTEM_CASH_CLEARING,
                balance = Money.zero("USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )
        }.isInstanceOf(ValidationException::class.java)

        val negativeClearing =
            CashAccount(
                id = accountId,
                userId = null,
                accountType = LedgerAccountType.SYSTEM_CASH_CLEARING,
                balance = Money.of(BigDecimal("-500.0000"), "USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )
        assertThat(negativeClearing.balance).isEqualTo(Money.of("-500.0000", "USD"))
    }

    @Test
    fun `credit increases balance and updates timestamp on active account`() {
        val initial = CashAccount.openUserCash(userId = userId, now = createdAt, id = accountId)

        val credited = initial.credit(Money.of("250.5000", "USD"), updatedAt)

        assertThat(credited.balance).isEqualTo(Money.of("250.5000", "USD"))
        assertThat(credited.updatedAt).isEqualTo(updatedAt)
        assertThat(initial.balance).isEqualTo(Money.zero("USD"))
    }

    @Test
    fun `debit reduces user cash balance and rejects overdraft`() {
        val funded =
            CashAccount
                .openUserCash(userId = userId, now = createdAt, id = accountId)
                .credit(Money.of("100.0000", "USD"), createdAt)

        val debited = funded.debit(Money.of("40.2500", "USD"), updatedAt)
        assertThat(debited.balance).isEqualTo(Money.of("59.7500", "USD"))
        assertThat(debited.updatedAt).isEqualTo(updatedAt)

        assertThatThrownBy {
            debited.debit(Money.of("60.0000", "USD"), updatedAt)
        }.isInstanceOf(InsufficientFundsException::class.java)
            .satisfies({ ex ->
                val domainEx = ex as InsufficientFundsException
                assertThat(domainEx.details).hasSize(1)
                assertThat(domainEx.details.first().field).isEqualTo("amount")
            })
    }

    @Test
    fun `system clearing account allows debit below zero`() {
        val clearing =
            CashAccount(
                id = accountId,
                userId = null,
                accountType = LedgerAccountType.SYSTEM_CASH_CLEARING,
                balance = Money.zero("USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )

        val debited = clearing.debit(Money.of("1000.0000", "USD"), updatedAt)

        assertThat(debited.balance).isEqualTo(Money.of("-1000.0000", "USD"))
        assertThat(debited.updatedAt).isEqualTo(updatedAt)
    }

    @Test
    fun `credit and debit reject frozen account, currency mismatch, and non-positive amounts`() {
        val frozen =
            CashAccount(
                id = accountId,
                userId = userId,
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.of("100.0000", "USD"),
                status = AccountStatus.FROZEN,
                version = 0L,
                updatedAt = createdAt,
            )

        assertThatThrownBy { frozen.credit(Money.of("10.0000", "USD"), updatedAt) }
            .isInstanceOf(AccountFrozenException::class.java)
        assertThatThrownBy { frozen.debit(Money.of("10.0000", "USD"), updatedAt) }
            .isInstanceOf(AccountFrozenException::class.java)

        val active = frozen.copy(status = AccountStatus.ACTIVE)

        assertThatThrownBy { active.credit(Money.of("10.0000", "EUR"), updatedAt) }
            .isInstanceOf(CurrencyMismatchException::class.java)
        assertThatThrownBy { active.debit(Money.of("10.0000", "EUR"), updatedAt) }
            .isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy { active.credit(Money.zero("USD"), updatedAt) }
            .isInstanceOf(InvalidAmountException::class.java)
        assertThatThrownBy { active.debit(Money.of("-5.0000", "USD"), updatedAt) }
            .isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `USER_CASH enforces cumulative balance cap while SYSTEM control accounts remain uncapped`() {
        val atCap =
            CashAccount(
                id = accountId,
                userId = userId,
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.of("99999999.0000", "USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )

        val exactMax = atCap.credit(Money.of("1.0000", "USD"), updatedAt)
        assertThat(exactMax.balance).isEqualTo(Money.of("100000000.0000", "USD"))

        assertThatThrownBy {
            exactMax.credit(Money.of("0.0001", "USD"), updatedAt)
        }.isInstanceOf(InvalidAmountException::class.java)

        val systemPool =
            CashAccount(
                id = AccountId.generate(),
                userId = null,
                accountType = LedgerAccountType.SYSTEM_INVESTMENT_POOL,
                balance = Money.of("100000000.0000", "USD"),
                status = AccountStatus.ACTIVE,
                version = 0L,
                updatedAt = createdAt,
            )
        val uncapped = systemPool.credit(Money.of("50000000.0000", "USD"), updatedAt)
        assertThat(uncapped.balance).isEqualTo(Money.of("150000000.0000", "USD"))
    }
}
