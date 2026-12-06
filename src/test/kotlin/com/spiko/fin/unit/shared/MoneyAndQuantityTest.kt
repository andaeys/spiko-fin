package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.SystemClockProvider
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("Money, Quantity, Identifiers & ClockProvider Unit Tests")
class MoneyAndQuantityTest {
    @Test
    fun `Money defaults to USD, normalizes scale to 4, and supports arithmetic`() {
        val a = Money.of("100.50")
        val b = Money.of(BigDecimal("25.12505"), "usd")

        assertThat(a.currency).isEqualTo(Money.DEFAULT_CURRENCY)
        assertThat(a.amount.scale()).isEqualTo(4)
        assertThat(b.currency).isEqualTo("USD")
        assertThat(b.toPlainString()).isEqualTo("25.1250")

        val sum = a + b
        assertThat(sum.toPlainString()).isEqualTo("125.6250")
        assertThat((a - b).toPlainString()).isEqualTo("75.3750")
        assertThat((a * BigDecimal("2")).toPlainString()).isEqualTo("201.0000")
        assertThat(a.compareTo(b)).isGreaterThan(0)
        assertThat(a.isPositive()).isTrue()
        assertThat(Money.zero().isZero()).isTrue()
        assertThat(Money.of("-1.00").isNegative()).isTrue()
        assertThat(a).isEqualTo(Money.of("100.5000", "USD"))
        assertThat(a.hashCode()).isEqualTo(Money.of("100.5", "USD").hashCode())
        assertThat(a.toString()).isEqualTo("100.5000 USD")
    }

    @Test
    fun `Money rejects currency mismatch, invalid currency codes, and bad formats`() {
        val usd = Money.of("10.00", "USD")
        val eur = Money.of("10.00", "EUR")

        assertThatThrownBy { usd + eur }
            .isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy { usd - eur }
            .isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy { usd.compareTo(eur) }
            .isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy { Money.of("10.00", "US") }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { Money.of("not-a-number") }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { Money.zero().requirePositive() }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { Money.of("-0.01").requireNonNegative() }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThat(Money.of("1.00").requirePositive().isPositive()).isTrue()
        assertThat(Money.zero().requireNonNegative().isZero()).isTrue()
    }

    @Test
    fun `Quantity normalizes scale to 8, computes truncated buy allocation, and enforces guards`() {
        val q1 = Quantity.of("1.5")
        val q2 = Quantity.fromBuyAllocation(BigDecimal("100.00"), BigDecimal("3.00"))

        assertThat(q1.units.scale()).isEqualTo(8)
        assertThat(q1.toPlainString()).isEqualTo("1.50000000")
        assertThat(q2.toPlainString()).isEqualTo("33.33333333")
        assertThat((q1 + q2).toPlainString()).isEqualTo("34.83333333")
        assertThat((q2 - q1).toPlainString()).isEqualTo("31.83333333")
        assertThat(q2.compareTo(q1)).isGreaterThan(0)
        assertThat(q1.isPositive()).isTrue()
        assertThat(Quantity.zero().isZero()).isTrue()
        assertThat(Quantity.of("-1").isNegative()).isTrue()
        assertThat(q1).isEqualTo(Quantity.of(BigDecimal("1.50")))
        assertThat(q1.hashCode()).isEqualTo(Quantity.of("1.50000000").hashCode())
        assertThat(q1.toString()).isEqualTo("1.50000000")

        assertThat(q1.requirePositive().isPositive()).isTrue()
        assertThat(Quantity.zero().requireNonNegative().isZero()).isTrue()

        assertThatThrownBy { Quantity.of("abc") }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { Quantity.zero().requirePositive() }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { Quantity.of("-0.0001").requireNonNegative() }
            .isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `UUIDv7 typed identifiers are comparable and SystemClockProvider returns fixed clock instant`() {
        val userId = UserId.generate()
        val acc1 = AccountId.generate()
        val acc2 = AccountId.generate()
        val prod1 = ProductId.generate()
        val prod2 = ProductId.generate()
        val orderId = OrderId.generate()
        val ledgerTxId = LedgerTransactionId.generate()
        val holdingId = HoldingId.generate()

        assertThat(userId.toString()).isEqualTo(userId.value.toString())
        assertThat(acc1.compareTo(acc2)).isEqualTo(acc1.value.compareTo(acc2.value))
        assertThat(prod1.compareTo(prod2)).isEqualTo(prod1.value.compareTo(prod2.value))
        assertThat(orderId.toString()).isEqualTo(orderId.value.toString())
        assertThat(ledgerTxId.toString()).isEqualTo(ledgerTxId.value.toString())
        assertThat(holdingId.toString()).isEqualTo(holdingId.value.toString())

        val fixedInstant = Instant.parse("2026-11-27T10:00:00Z")
        val clockProvider = SystemClockProvider(Clock.fixed(fixedInstant, ZoneOffset.UTC))
        assertThat(clockProvider.now()).isEqualTo(fixedInstant)
        assertThat(clockProvider.clock().zone).isEqualTo(ZoneOffset.UTC)
    }
}
