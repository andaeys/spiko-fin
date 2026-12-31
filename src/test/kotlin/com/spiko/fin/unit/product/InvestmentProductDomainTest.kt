package com.spiko.fin.unit.product

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.BelowMinimumAmountException
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ProductNotTradableException
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@DisplayName("InvestmentProduct Domain Tests")
class InvestmentProductDomainTest {
    private val createdAt = Instant.parse("2026-12-31T02:00:00Z")
    private val updatedAt = Instant.parse("2026-12-31T03:00:00Z")

    @Test
    fun `create normalizes code, name, currency, NAV scale 8, min investment scale 4, and initial price point`() {
        val created =
            InvestmentProduct.create(
                code = "  tbill_usd-1  ",
                name = "  US Treasury Bill Fund  ",
                productType = ProductType.MONEY_MARKET,
                currency = " usd ",
                currentNav = BigDecimal("100.123456785"),
                minInvestmentAmount = BigDecimal("250.12555"),
                feeBps = 25,
                now = createdAt,
            )

        val product = created.product
        val pricePoint = created.initialPricePoint

        assertThat(product.code).isEqualTo("TBILL_USD-1")
        assertThat(product.name).isEqualTo("US Treasury Bill Fund")
        assertThat(product.productType).isEqualTo(ProductType.MONEY_MARKET)
        assertThat(product.currency).isEqualTo("USD")
        assertThat(product.currentNav.scale()).isEqualTo(FinancialRounding.PRICE_SCALE)
        // HALF_EVEN: 100.123456785 -> 100.12345678 (8 is even)
        assertThat(product.currentNav).isEqualByComparingTo("100.12345678")
        assertThat(product.minInvestmentAmount.amount.scale()).isEqualTo(FinancialRounding.MONEY_SCALE)
        // HALF_EVEN: 250.12555 -> 250.1256 (6 is even)
        assertThat(product.minInvestmentAmount).isEqualTo(Money.of("250.1256", "USD"))
        assertThat(product.feeBps).isEqualTo(25)
        assertThat(product.status).isEqualTo(ProductStatus.ACTIVE)
        assertThat(product.version).isEqualTo(0L)
        assertThat(product.updatedAt).isEqualTo(createdAt)

        assertThat(pricePoint.productId).isEqualTo(product.id)
        assertThat(pricePoint.navPrice).isEqualTo(product.currentNav)
        assertThat(pricePoint.effectiveAt).isEqualTo(createdAt)
    }

    @Test
    fun `create rounds odd midpoint NAV up to even under HALF_EVEN and rejects values that round to zero`() {
        val roundedUp =
            InvestmentProduct.create(
                code = "GOLD_01",
                name = "Digital Gold Fund",
                productType = ProductType.GOLD,
                currentNav = BigDecimal("1.000000015"),
                minInvestmentAmount = BigDecimal("10.00"),
                feeBps = 0,
                now = createdAt,
            )
        assertThat(roundedUp.product.currentNav).isEqualTo(BigDecimal("1.00000002"))

        assertThatThrownBy {
            InvestmentProduct.create(
                code = "TINY_01",
                name = "Tiny Nav Product",
                productType = ProductType.EQUITY,
                currentNav = BigDecimal("0.000000004"),
                minInvestmentAmount = BigDecimal("10.00"),
                feeBps = 10,
                now = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            InvestmentProduct.create(
                code = "ZERO_01",
                name = "Zero Nav Product",
                productType = ProductType.EQUITY,
                currentNav = BigDecimal.ZERO,
                minInvestmentAmount = BigDecimal("10.00"),
                feeBps = 10,
                now = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            InvestmentProduct.create(
                code = "NEG_01",
                name = "Negative Nav Product",
                productType = ProductType.BOND,
                currentNav = BigDecimal("-1.50"),
                minInvestmentAmount = BigDecimal("10.00"),
                feeBps = 10,
                now = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `feeBps enforces inclusive 0 to 10000 boundaries`() {
        val minFee = validProduct().product.let { base -> base.copy(feeBps = FinancialRounding.MIN_FEE_BPS) }
        val maxFee = validProduct().product.let { base -> base.copy(feeBps = FinancialRounding.MAX_FEE_BPS) }
        assertThat(minFee.feeBps).isEqualTo(0)
        assertThat(maxFee.feeBps).isEqualTo(10_000)

        assertThatThrownBy { validProduct().product.copy(feeBps = -1) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { validProduct().product.copy(feeBps = 10_001) }
            .isInstanceOf(ValidationException::class.java)
    }

    @Test
    fun `constructor enforces code, name, currency, NAV, minInvestmentAmount, and version invariants`() {
        val base = validProduct().product

        assertThatThrownBy { base.copy(code = "a") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(code = "lowercase") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(code = "-BADCODE") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(code = "A".repeat(InvestmentProduct.MAX_CODE_LENGTH + 1)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(code = "  VALID_CODE") }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { base.copy(name = "A") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(name = "  Untrimmed Name") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { base.copy(name = "N".repeat(InvestmentProduct.MAX_NAME_LENGTH + 1)) }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { base.copy(currency = "EUR") }
            .isInstanceOf(CurrencyMismatchException::class.java)
        assertThatThrownBy { base.copy(currency = "usd") }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { base.copy(currentNav = BigDecimal.ZERO) }
            .isInstanceOf(InvalidAmountException::class.java)
        assertThatThrownBy { base.copy(minInvestmentAmount = Money.zero("USD")) }
            .isInstanceOf(InvalidAmountException::class.java)
        assertThatThrownBy { base.copy(minInvestmentAmount = Money.of("10.00", "EUR")) }
            .isInstanceOf(CurrencyMismatchException::class.java)
        assertThatThrownBy { base.copy(version = -1L) }
            .isInstanceOf(ValidationException::class.java)
    }

    @Test
    fun `updateNav rounds price, updates timestamp immutably, and returns matching price point`() {
        val original = validProduct().product

        val navResult = original.updateNav(BigDecimal("105.987654325"), updatedAt)

        assertThat(navResult.product.currentNav).isEqualTo(BigDecimal("105.98765432"))
        assertThat(navResult.product.updatedAt).isEqualTo(updatedAt)
        assertThat(original.currentNav).isEqualTo(BigDecimal("100.00000000"))

        assertThat(navResult.pricePoint.productId).isEqualTo(original.id)
        assertThat(navResult.pricePoint.navPrice).isEqualTo(BigDecimal("105.98765432"))
        assertThat(navResult.pricePoint.effectiveAt).isEqualTo(updatedAt)

        assertThatThrownBy { original.updateNav(BigDecimal("0.000000001"), updatedAt) }
            .isInstanceOf(InvalidAmountException::class.java)
    }

    @Test
    fun `suspend, activate, transitionStatus, and requireTradable enforce trading status`() {
        val active = validProduct().product
        active.requireTradable()

        val suspended = active.suspend(updatedAt)
        assertThat(suspended.status).isEqualTo(ProductStatus.SUSPENDED)
        assertThat(suspended.updatedAt).isEqualTo(updatedAt)
        assertThatThrownBy { suspended.requireTradable() }
            .isInstanceOf(ProductNotTradableException::class.java)

        val reactivated = suspended.activate(updatedAt.plusSeconds(60))
        assertThat(reactivated.status).isEqualTo(ProductStatus.ACTIVE)
        assertThat(reactivated.updatedAt).isEqualTo(updatedAt.plusSeconds(60))
        reactivated.requireTradable()

        val transitioned = reactivated.transitionStatus(ProductStatus.SUSPENDED, updatedAt.plusSeconds(120))
        assertThat(transitioned.status).isEqualTo(ProductStatus.SUSPENDED)
    }

    @Test
    fun `requireMinimumInvestment enforces minimum threshold and matching currency`() {
        val product = validProduct(minInvestment = BigDecimal("100.00")).product

        product.requireMinimumInvestment(Money.of("100.0000", "USD"))
        product.requireMinimumInvestment(Money.of("250.5000", "USD"))

        assertThatThrownBy { product.requireMinimumInvestment(Money.of("99.9999", "USD")) }
            .isInstanceOf(BelowMinimumAmountException::class.java)
        assertThatThrownBy { product.requireMinimumInvestment(Money.of("150.0000", "EUR")) }
            .isInstanceOf(CurrencyMismatchException::class.java)
    }

    @Test
    fun `ProductPricePoint enforces strictly positive NAV both directly and via create factory`() {
        val productId = ProductId.generate()
        val created = ProductPricePoint.create(productId, BigDecimal("12.345678915"), createdAt)
        assertThat(created.productId).isEqualTo(productId)
        assertThat(created.navPrice).isEqualTo(BigDecimal("12.34567892"))
        assertThat(created.effectiveAt).isEqualTo(createdAt)

        assertThatThrownBy {
            ProductPricePoint(
                id = UUID.randomUUID(),
                productId = productId,
                navPrice = BigDecimal.ZERO,
                effectiveAt = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            ProductPricePoint(
                id = UUID.randomUUID(),
                productId = productId,
                navPrice = BigDecimal("-0.01"),
                effectiveAt = createdAt,
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            ProductPricePoint.create(productId, BigDecimal("0.000000004"), createdAt)
        }.isInstanceOf(InvalidAmountException::class.java)
    }

    private fun validProduct(minInvestment: BigDecimal = BigDecimal("100.00")) =
        InvestmentProduct.create(
            code = "MF_EQ_01",
            name = "Spiko Equity Growth Fund",
            productType = ProductType.MUTUAL_FUND,
            currency = "USD",
            currentNav = BigDecimal("100.00"),
            minInvestmentAmount = minInvestment,
            feeBps = 50,
            now = createdAt,
        )
}
