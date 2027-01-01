package com.spiko.fin.unit.portfolio

import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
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
import java.util.UUID

@DisplayName("PortfolioHolding Domain Unit Tests")
class PortfolioHoldingDomainTest {
    private val userId = UserId(UUID.fromString("019a7c2b-0000-7000-8000-000000000010"))
    private val productId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000101"))
    private val now = Instant.parse("2027-01-01T02:00:00Z")

    @Test
    fun `first buy and subsequent buy update weighted-average all-in cost basis accurately`() {
        val empty = PortfolioHolding.empty(userId, productId, "USD", now)
        assertThat(empty.isActive()).isFalse()

        val afterFirst = empty.applyBuy(Quantity.of("10.00000000"), Money.of("1002.5000"), now)
        assertThat(afterFirst.isActive()).isTrue()
        assertThat(afterFirst.units).isEqualTo(Quantity.of("10.00000000"))
        assertThat(afterFirst.totalCostBasis).isEqualTo(Money.of("1002.5000"))
        assertThat(afterFirst.avgCostBasis).isEqualTo(BigDecimal("100.25000000"))

        val afterSecond = afterFirst.applyBuy(Quantity.of("10.00000000"), Money.of("1203.0000"), now.plusSeconds(60))
        assertThat(afterSecond.units).isEqualTo(Quantity.of("20.00000000"))
        assertThat(afterSecond.totalCostBasis).isEqualTo(Money.of("2205.5000"))
        assertThat(afterSecond.avgCostBasis).isEqualTo(BigDecimal("110.27500000"))
    }

    @Test
    fun `partial sell keeps avgCostBasis unchanged and records realized PnL`() {
        val holding =
            PortfolioHolding
                .empty(userId, productId, "USD", now)
                .applyBuy(Quantity.of("20.00000000"), Money.of("2000.0000"), now)

        val result = holding.applySell(Quantity.of("5.00000000"), Money.of("598.5000"), now.plusSeconds(120))

        assertThat(result.holding.units).isEqualTo(Quantity.of("15.00000000"))
        assertThat(result.holding.avgCostBasis).isEqualTo(BigDecimal("100.00000000"))
        assertThat(result.costBasisRemoved).isEqualTo(Money.of("500.0000"))
        assertThat(result.holding.totalCostBasis).isEqualTo(Money.of("1500.0000"))
        assertThat(result.tradeRealizedPnl).isEqualTo(Money.of("98.5000"))
        assertThat(result.holding.realizedPnl).isEqualTo(Money.of("98.5000"))
    }

    @Test
    fun `full sell zeros units and cost basis cleanly while retaining realized PnL and absorbing rounding residual`() {
        val holding =
            PortfolioHolding
                .empty(userId, productId, "USD", now)
                .applyBuy(Quantity.of("3.00000000"), Money.of("100.0000"), now)
        val afterPartial = holding.applySell(Quantity.of("1.00000000"), Money.of("40.0000"), now.plusSeconds(60))
        val afterFull =
            afterPartial.holding.applySell(Quantity.of("2.00000000"), Money.of("80.0000"), now.plusSeconds(120))

        assertThat(afterFull.holding.units.isZero()).isTrue()
        assertThat(afterFull.holding.isActive()).isFalse()
        assertThat(afterFull.holding.totalCostBasis).isEqualTo(Money.zero("USD"))
        assertThat(afterFull.holding.avgCostBasis).isEqualTo(BigDecimal("0.00000000"))
        // Round-trip conservation: total proceeds (40 + 80 = 120) - total cost (100) = 20.0000 exact
        assertThat(afterFull.holding.realizedPnl).isEqualTo(Money.of("20.0000"))
    }

    @Test
    fun `selling more units than held throws InsufficientHoldingsException`() {
        val holding =
            PortfolioHolding
                .empty(userId, productId, "USD", now)
                .applyBuy(Quantity.of("4.00000000"), Money.of("400.0000"), now)

        assertThatThrownBy {
            holding.applySell(Quantity.of("4.00000001"), Money.of("450.0000"), now.plusSeconds(60))
        }.isInstanceOf(InsufficientHoldingsException::class.java)
    }

    @Test
    fun `constructor invariants reject zero-unit cost residuals`() {
        assertThatThrownBy {
            PortfolioHolding(
                id = HoldingId.generate(),
                userId = userId,
                productId = productId,
                units = Quantity.zero(),
                avgCostBasis = BigDecimal("10.00000000"),
                totalCostBasis = Money.zero("USD"),
                realizedPnl = Money.zero("USD"),
                version = 0L,
                updatedAt = now,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            PortfolioHolding(
                id = HoldingId.generate(),
                userId = userId,
                productId = productId,
                units = Quantity.zero(),
                avgCostBasis = BigDecimal.ZERO,
                totalCostBasis = Money.of("1.0000"),
                realizedPnl = Money.zero("USD"),
                version = 0L,
                updatedAt = now,
            )
        }.isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `constructor invariants reject negative values, currency mismatch, and negative version`() {
        assertThatThrownBy {
            PortfolioHolding(
                id = HoldingId.generate(),
                userId = userId,
                productId = productId,
                units = Quantity.of("1.00000000"),
                avgCostBasis = BigDecimal("-1.00000000"),
                totalCostBasis = Money.of("1.0000"),
                realizedPnl = Money.zero("USD"),
                version = 0L,
                updatedAt = now,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            PortfolioHolding(
                id = HoldingId.generate(),
                userId = userId,
                productId = productId,
                units = Quantity.of("1.00000000"),
                avgCostBasis = BigDecimal("1.00000000"),
                totalCostBasis = Money.of("1.0000", "USD"),
                realizedPnl = Money.zero("EUR"),
                version = 0L,
                updatedAt = now,
            )
        }.isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy {
            PortfolioHolding(
                id = HoldingId.generate(),
                userId = userId,
                productId = productId,
                units = Quantity.zero(),
                avgCostBasis = BigDecimal.ZERO,
                totalCostBasis = Money.zero("USD"),
                realizedPnl = Money.zero("USD"),
                version = -1L,
                updatedAt = now,
            )
        }.isInstanceOf(ValidationException::class.java)
    }

    @Test
    fun `withCurrency re-hydrates money currencies accurately`() {
        val holding =
            PortfolioHolding
                .empty(userId, productId, "USD", now)
                .applyBuy(Quantity.of("2.00000000"), Money.of("200.0000", "USD"), now)
                .withCurrency("eur")

        assertThat(holding.currency).isEqualTo("EUR")
        assertThat(holding.totalCostBasis).isEqualTo(Money.of("200.0000", "EUR"))
        assertThat(holding.realizedPnl).isEqualTo(Money.zero("EUR"))
    }
}
