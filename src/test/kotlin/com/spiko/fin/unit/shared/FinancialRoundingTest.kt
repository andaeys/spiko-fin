package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

@DisplayName("FinancialRounding Unit Tests")
class FinancialRoundingTest {
    @ParameterizedTest(name = "roundMoney({0}) = {1}")
    @CsvSource(
        "100.00005, 100.0000",
        "100.00015, 100.0002",
        "100.00025, 100.0002",
        "100.00035, 100.0004",
        "123.45674, 123.4567",
        "123.45676, 123.4568",
        "0, 0.0000",
    )
    fun `roundMoney applies HALF_EVEN Bankers Rounding to scale 4`(
        input: String,
        expected: String,
    ) {
        val result = FinancialRounding.roundMoney(BigDecimal(input))

        assertThat(result).isEqualByComparingTo(BigDecimal(expected))
        assertThat(result.scale()).isEqualTo(FinancialRounding.MONEY_SCALE)
    }

    @ParameterizedTest(name = "calculateFee(gross={0}, feeBps={1}) = {2}")
    @CsvSource(
        "500.0000, 25, 1.2500",
        "1000.0000, 0, 0.0000",
        "0.0000, 25, 0.0000",
        "100.0000, 10000, 100.0000",
        "33.3300, 25, 0.0834",
        "10.0020, 25, 0.0251",
        "10.0060, 25, 0.0251",
        "10.0100, 25, 0.0251",
        "10.0140, 25, 0.0251",
        "0.0001, 1, 0.0001",
        "0.0100, 25, 0.0001",
    )
    fun `calculateFee rounds UP to scale 4 when feeBps and grossAmount are positive`(
        gross: String,
        feeBps: Int,
        expectedFee: String,
    ) {
        val fee = FinancialRounding.calculateFee(BigDecimal(gross), feeBps)

        assertThat(fee).isEqualByComparingTo(BigDecimal(expectedFee))
        assertThat(fee.scale()).isEqualTo(FinancialRounding.MONEY_SCALE)
    }

    @Test
    fun `calculateFee rejects negative gross amount and out-of-range feeBps`() {
        assertThatThrownBy { FinancialRounding.calculateFee(BigDecimal("-1.00"), 25) }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { FinancialRounding.calculateFee(BigDecimal("100.00"), -1) }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { FinancialRounding.calculateFee(BigDecimal("100.00"), 10_001) }
            .isInstanceOf(ValidationException::class.java)
    }

    @ParameterizedTest(name = "roundPrice({0}) = {1}")
    @CsvSource(
        "100.123456785, 100.12345678",
        "100.123456795, 100.12345680",
        "1.5, 1.50000000",
    )
    fun `roundPrice normalizes NAV to scale 8 using HALF_EVEN`(
        input: String,
        expected: String,
    ) {
        val rounded = FinancialRounding.roundPrice(BigDecimal(input))

        assertThat(rounded).isEqualByComparingTo(BigDecimal(expected))
        assertThat(rounded.scale()).isEqualTo(FinancialRounding.PRICE_SCALE)
    }

    @ParameterizedTest(name = "calculateBuyUnits(gross={0}, nav={1}) = {2}")
    @CsvSource(
        "500.0000, 100.25000000, 4.98753117",
        "100.0000, 3.00000000, 33.33333333",
        "1.0000, 3.00000000, 0.33333333",
        "0.0000, 10.00000000, 0.00000000",
        "2.0000, 3.00000000, 0.66666666",
    )
    fun `calculateBuyUnits truncates DOWN to scale 8 preventing fractional dust credit`(
        gross: String,
        nav: String,
        expectedUnits: String,
    ) {
        val units = FinancialRounding.calculateBuyUnits(BigDecimal(gross), BigDecimal(nav))

        assertThat(units).isEqualByComparingTo(BigDecimal(expectedUnits))
        assertThat(units.scale()).isEqualTo(FinancialRounding.UNIT_SCALE)
    }

    @Test
    fun `calculateBuyUnits rejects negative gross or non-positive NAV`() {
        assertThatThrownBy { FinancialRounding.calculateBuyUnits(BigDecimal("-0.01"), BigDecimal("10.00")) }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { FinancialRounding.calculateBuyUnits(BigDecimal("100.00"), BigDecimal.ZERO) }
            .isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy { FinancialRounding.calculateBuyUnits(BigDecimal("100.00"), BigDecimal("-5.00")) }
            .isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `roundUnits handles 8 decimal scale and divideIntermediate preserves DECIMAL128 precision`() {
        val units = FinancialRounding.roundUnits(BigDecimal("1.234567895"))
        assertThat(units).isEqualByComparingTo(BigDecimal("1.23456790"))
        assertThat(units.scale()).isEqualTo(FinancialRounding.UNIT_SCALE)

        val quotient = FinancialRounding.divideIntermediate(BigDecimal.ONE, BigDecimal("3"))
        assertThat(quotient.toPlainString()).startsWith("0.33333333333333333333")

        assertThatThrownBy { FinancialRounding.divideIntermediate(BigDecimal.ONE, BigDecimal.ZERO) }
            .isInstanceOf(InvalidAmountException::class.java)
    }

    @ParameterizedTest(name = "calculatePercentage({0} / {1}) = {2}%")
    @CsvSource(
        "25.0000, 100.0000, 25.0000",
        "1.0000, 3.0000, 33.3333",
        "2.0000, 3.0000, 66.6667",
        "50.0000, 0.0000, 0.0000",
    )
    fun `calculatePercentage handles repeating decimals and safe zero denominator`(
        numerator: String,
        denominator: String,
        expected: String,
    ) {
        val pct = FinancialRounding.calculatePercentage(BigDecimal(numerator), BigDecimal(denominator))

        assertThat(pct).isEqualByComparingTo(BigDecimal(expected))
        assertThat(pct.scale()).isEqualTo(FinancialRounding.PERCENTAGE_SCALE)
    }
}
