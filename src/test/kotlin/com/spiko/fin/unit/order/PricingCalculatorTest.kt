package com.spiko.fin.unit.order

import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.order.domain.PricingCalculator
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.Quantity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

@DisplayName("PricingCalculator Unit Tests")
class PricingCalculatorTest {
    @ParameterizedTest(name = "{0}: buy {1} at NAV {2} fee {3}bps -> units={4}, fee={5}, net={6}")
    @Suppress("LongParameterList")
    @CsvSource(
        "MONEY_MARKET, 500.0000, 100.25000000, 10, 4.98753117, 0.5000, 500.5000",
        "BOND,         1000.0000, 102.50000000, 15, 9.75609756, 1.5000, 1001.5000",
        "MUTUAL_FUND,  500.0000, 125.00000000, 25, 4.00000000, 1.2500, 501.2500",
        "EQUITY,       100.0000, 210.75000000, 20, 0.47449584, 0.2000, 100.2000",
        "GOLD,         250.0000, 85.40000000,  30, 2.92740046, 0.7500, 250.7500",
        "MONEY_MARKET, 100.0000, 100.00000000,  0, 1.00000000, 0.0000, 100.0000",
    )
    fun `calculateBuy computes exact UP-rounded fees and DOWN-truncated fractional units across all product types`(
        productType: ProductType,
        gross: String,
        nav: String,
        feeBps: Int,
        expectedUnits: String,
        expectedFee: String,
        expectedNet: String,
    ) {
        assertThat(productType).isNotNull
        val quote = PricingCalculator.calculateBuy(Money.of(gross, "USD"), BigDecimal(nav), feeBps)

        assertThat(quote.side).isEqualTo(OrderSide.BUY)
        assertThat(quote.units).isEqualTo(Quantity.of(expectedUnits))
        assertThat(quote.grossAmount).isEqualTo(Money.of(gross, "USD"))
        assertThat(quote.feeAmount).isEqualTo(Money.of(expectedFee, "USD"))
        assertThat(quote.netAmount).isEqualTo(Money.of(expectedNet, "USD"))
    }

    @ParameterizedTest(name = "sell {0} units at NAV {1} fee {2}bps -> gross={3}, fee={4}, net={5}")
    @Suppress("LongParameterList")
    @CsvSource(
        "4.00000000, 150.00000000, 25, 600.0000, 1.5000, 598.5000",
        "2.50000000, 100.00000000, 10, 250.0000, 0.2500, 249.7500",
        "1.00000000, 85.40000000,   0,  85.4000, 0.0000,  85.4000",
        "0.00100000, 10.00000000,  25,   0.0100, 0.0001,   0.0099",
    )
    fun `calculateSell computes gross, UP-rounded fee with micro-trade floor, and net proceeds`(
        units: String,
        nav: String,
        feeBps: Int,
        expectedGross: String,
        expectedFee: String,
        expectedNet: String,
    ) {
        val quote = PricingCalculator.calculateSell(Quantity.of(units), BigDecimal(nav), feeBps, "USD")

        assertThat(quote.side).isEqualTo(OrderSide.SELL)
        assertThat(quote.grossAmount).isEqualTo(Money.of(expectedGross, "USD"))
        assertThat(quote.feeAmount).isEqualTo(Money.of(expectedFee, "USD"))
        assertThat(quote.netAmount).isEqualTo(Money.of(expectedNet, "USD"))
    }

    @Test
    fun `calculateBuy truncates DOWN never rounding up and rejects dust yielding zero units`() {
        // 100 / 3 = 33.333333333... -> DOWN = 33.33333333
        val quote = PricingCalculator.calculateBuy(Money.of("100.0000"), BigDecimal("3.00000000"), 0)
        assertThat(quote.units).isEqualTo(Quantity.of("33.33333333"))

        // 0.0001 / 100000 = 0.000000001 -> DOWN = 0.00000000 -> rejected
        assertThatThrownBy {
            PricingCalculator.calculateBuy(Money.of("0.0001"), BigDecimal("100000.00000000"), 0)
        }.isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `calculateSell rejects 100 percent fee or non-positive NAV`() {
        assertThatThrownBy {
            PricingCalculator.calculateSell(Quantity.of("1.00000000"), BigDecimal("100.00000000"), 10_000, "USD")
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            PricingCalculator.calculateBuy(Money.of("100.0000"), BigDecimal.ZERO, 10)
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            PricingCalculator.calculateBuy(Money.of("100.0000"), BigDecimal("0.000000001"), 10)
        }.isInstanceOf(InvalidAmountException::class.java)
    }
}
