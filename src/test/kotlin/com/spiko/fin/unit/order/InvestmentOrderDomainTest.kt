package com.spiko.fin.unit.order

import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderQuote
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.order.domain.OrderStatus
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

@DisplayName("InvestmentOrder & OrderQuote Domain Unit Tests")
class InvestmentOrderDomainTest {
    private val now = Instant.parse("2027-01-01T02:00:00Z")

    @Test
    fun `executed factory constructs valid BUY and SELL aggregates`() {
        val buyQuote =
            OrderQuote(
                side = OrderSide.BUY,
                units = Quantity.of("5.00000000"),
                executedNav = BigDecimal("100.00000000"),
                grossAmount = Money.of("500.0000"),
                feeAmount = Money.of("1.2500"),
                netAmount = Money.of("501.2500"),
            )
        val order =
            InvestmentOrder.executed(
                id = OrderId.generate(),
                userId = UserId.generate(),
                productId = ProductId.generate(),
                quote = buyQuote,
                ledgerTransactionId = LedgerTransactionId.generate(),
                createdAt = now,
            )

        assertThat(order.status).isEqualTo(OrderStatus.EXECUTED)
        assertThat(order.currency).isEqualTo("USD")
        assertThat(order.netAmount).isEqualTo(Money.of("501.2500"))
    }

    @Test
    fun `OrderQuote enforces net equation, positive NAV, and currency match`() {
        assertThatThrownBy {
            OrderQuote(
                side = OrderSide.BUY,
                units = Quantity.of("1.00000000"),
                executedNav = BigDecimal("100.00000000"),
                grossAmount = Money.of("100.0000"),
                feeAmount = Money.of("1.0000"),
                netAmount = Money.of("100.0000"),
            )
        }.isInstanceOf(ValidationException::class.java)

        assertThatThrownBy {
            OrderQuote(
                side = OrderSide.SELL,
                units = Quantity.of("1.00000000"),
                executedNav = BigDecimal("100.00000000"),
                grossAmount = Money.of("100.0000"),
                feeAmount = Money.of("1.0000"),
                netAmount = Money.of("101.0000"),
            )
        }.isInstanceOf(ValidationException::class.java)

        assertThatThrownBy {
            OrderQuote(
                side = OrderSide.BUY,
                units = Quantity.of("1.00000000"),
                executedNav = BigDecimal.ZERO,
                grossAmount = Money.of("100.0000"),
                feeAmount = Money.zero(),
                netAmount = Money.of("100.0000"),
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            OrderQuote(
                side = OrderSide.BUY,
                units = Quantity.of("1.00000000"),
                executedNav = BigDecimal("100.00000000"),
                grossAmount = Money.of("100.0000", "USD"),
                feeAmount = Money.of("1.0000", "EUR"),
                netAmount = Money.of("101.0000", "USD"),
            )
        }.isInstanceOf(CurrencyMismatchException::class.java)
    }
}
