package com.spiko.fin.unit.portfolio

import com.spiko.fin.account.application.port.`in`.GetAccountBalanceUseCase
import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.portfolio.application.port.`in`.ApplyBuyHoldingCommand
import com.spiko.fin.portfolio.application.port.`in`.ApplySellHoldingCommand
import com.spiko.fin.portfolio.application.port.out.HoldingRepositoryPort
import com.spiko.fin.portfolio.application.service.PortfolioService
import com.spiko.fin.portfolio.domain.HoldingValuation
import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.portfolio.domain.PortfolioSummary
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@DisplayName("PortfolioService Unit Tests")
class PortfolioServiceTest {
    private val holdingRepositoryPort = mockk<HoldingRepositoryPort>()
    private val getAccountBalanceUseCase = mockk<GetAccountBalanceUseCase>()
    private val getProductUseCase = mockk<GetProductUseCase>()
    private val now = Instant.parse("2027-01-01T02:00:00Z")
    private val clockProvider = mockk<ClockProvider> { every { now() } returns now }

    private val service =
        PortfolioService(holdingRepositoryPort, getAccountBalanceUseCase, getProductUseCase, clockProvider)

    private val userId = UserId(UUID.fromString("019a7c2b-0000-7000-8000-000000000010"))
    private val mmfId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000101"))
    private val goldId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000105"))
    private val bondId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000102"))

    @Test
    fun `getPortfolio returns empty allocations and zero totals when investor has no holdings`() {
        every { getAccountBalanceUseCase.getUserCashAccount(userId, "USD") } returns cashAccount("1000.0000")
        every { holdingRepositoryPort.findAllByUserId(userId) } returns emptyList()
        every { getProductUseCase.getProductsByIds(emptyList()) } returns emptyMap()

        val summary = service.getPortfolio(userId, "usd")

        assertThat(summary.currency).isEqualTo("USD")
        assertThat(summary.cashBalance).isEqualTo(Money.of("1000.0000"))
        assertThat(summary.totalMarketValue).isEqualTo(Money.zero("USD"))
        assertThat(summary.totalNetWorth).isEqualTo(Money.of("1000.0000"))
        assertThat(summary.totalUnrealizedPnlPct).isEqualTo(BigDecimal("0.0000"))
        assertThat(summary.holdings).isEmpty()
        assertThat(summary.allocationByProductType).isEmpty()
    }

    @Test
    fun `getPortfolio batches product lookup once, retains closed realized PnL, and computes allocations`() {
        val mmf = product(mmfId, "SPIKO-MMF-USD", ProductType.MONEY_MARKET, "110.00000000")
        val gold = product(goldId, "SPIKO-GLD-USD", ProductType.GOLD, "100.00000000")
        val bond = product(bondId, "SPIKO-BND-USD", ProductType.BOND, "100.00000000")

        val mmfHolding =
            PortfolioHolding
                .empty(userId, mmfId, "USD", now)
                .applyBuy(Quantity.of("10.00000000"), Money.of("1000.0000"), now)
        val goldHolding =
            PortfolioHolding
                .empty(userId, goldId, "USD", now)
                .applyBuy(Quantity.of("4.00000000"), Money.of("500.0000"), now)
        val closedBondHolding =
            PortfolioHolding
                .empty(userId, bondId, "USD", now)
                .applyBuy(Quantity.of("2.00000000"), Money.of("200.0000"), now)
                .applySell(Quantity.of("2.00000000"), Money.of("250.0000"), now.plusSeconds(60))
                .holding

        every { getAccountBalanceUseCase.getUserCashAccount(userId, "USD") } returns cashAccount("500.0000")
        every { holdingRepositoryPort.findAllByUserId(userId) } returns
            listOf(mmfHolding, goldHolding, closedBondHolding)
        every { getProductUseCase.getProductsByIds(listOf(mmfId, goldId, bondId)) } returns
            mapOf(mmfId to mmf, goldId to gold, bondId to bond)

        val summary = service.getPortfolio(userId, "USD")

        // Single batched lookup — zero N+1
        verify(exactly = 1) { getProductUseCase.getProductsByIds(listOf(mmfId, goldId, bondId)) }
        verify(exactly = 0) { getProductUseCase.getProduct(any()) }

        assertThat(summary.holdings).hasSize(2)
        assertThat(summary.holdings.map { it.productCode }).containsExactly("SPIKO-MMF-USD", "SPIKO-GLD-USD")
        assertThat(summary.totalCostBasis).isEqualTo(Money.of("1500.0000"))
        assertThat(summary.totalMarketValue).isEqualTo(Money.of("1500.0000"))
        assertThat(summary.totalNetWorth).isEqualTo(Money.of("2000.0000"))
        assertThat(summary.totalUnrealizedPnl).isEqualTo(Money.zero("USD"))
        assertThat(summary.totalRealizedPnl).isEqualTo(Money.of("50.0000"))

        val mmfAlloc = summary.allocationByProductType.first { it.productType == ProductType.MONEY_MARKET }
        val goldAlloc = summary.allocationByProductType.first { it.productType == ProductType.GOLD }
        assertThat(mmfAlloc.marketValue).isEqualTo(Money.of("1100.0000"))
        assertThat(mmfAlloc.allocationPct).isEqualTo(BigDecimal("73.3333"))
        assertThat(goldAlloc.marketValue).isEqualTo(Money.of("400.0000"))
        assertThat(goldAlloc.allocationPct).isEqualTo(BigDecimal("26.6667"))
    }

    @Test
    fun `getHolding returns closed holding and throws 404 when never held`() {
        val bond = product(bondId, "SPIKO-BND-USD", ProductType.BOND, "105.00000000")
        val closedHolding =
            PortfolioHolding
                .empty(userId, bondId, "USD", now)
                .applyBuy(Quantity.of("2.00000000"), Money.of("200.0000"), now)
                .applySell(Quantity.of("2.00000000"), Money.of("230.0000"), now.plusSeconds(60))
                .holding

        every { holdingRepositoryPort.findByUserIdAndProductId(userId, bondId) } returns closedHolding
        every { getProductUseCase.getProduct(bondId) } returns bond

        val valuation = service.getHolding(userId, bondId)
        assertThat(valuation.units.isZero()).isTrue()
        assertThat(valuation.realizedPnl).isEqualTo(Money.of("30.0000"))

        every { holdingRepositoryPort.findByUserIdAndProductId(userId, goldId) } returns null
        assertThatThrownBy { service.getHolding(userId, goldId) }.isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `applyBuy initializes and saves holding and applySell rejects missing holding`() {
        val empty = PortfolioHolding.empty(userId, mmfId, "USD", now)
        every { holdingRepositoryPort.ensureRowExistsAndLock(userId, mmfId, "USD", now) } returns empty
        every { holdingRepositoryPort.save(any()) } answers { firstArg() }

        val updated =
            service.applyBuy(
                ApplyBuyHoldingCommand(userId, mmfId, Quantity.of("5.00000000"), Money.of("501.2500")),
            )
        assertThat(updated.units).isEqualTo(Quantity.of("5.00000000"))
        assertThat(updated.totalCostBasis).isEqualTo(Money.of("501.2500"))

        every { holdingRepositoryPort.findByUserIdAndProductIdForUpdate(userId, goldId, "USD") } returns null
        assertThatThrownBy {
            service.applySell(ApplySellHoldingCommand(userId, goldId, Quantity.of("1.00000000"), Money.of("100.0000")))
        }.isInstanceOf(InsufficientHoldingsException::class.java)
    }

    @Test
    fun `valuation and summary reject mismatched productId or currencies`() {
        val mmf = product(mmfId, "SPIKO-MMF-USD", ProductType.MONEY_MARKET, "100.00000000")
        val goldHolding = PortfolioHolding.empty(userId, goldId, "USD", now)
        val eurHolding = PortfolioHolding.empty(userId, mmfId, "EUR", now)

        assertThatThrownBy { HoldingValuation.calculate(goldHolding, mmf) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { HoldingValuation.calculate(eurHolding, mmf) }
            .isInstanceOf(CurrencyMismatchException::class.java)

        val usdValuation = HoldingValuation.calculate(PortfolioHolding.empty(userId, mmfId, "USD", now), mmf)
        assertThatThrownBy {
            PortfolioSummary.assemble(userId, Money.of("10.0000", "EUR"), listOf(usdValuation), now)
        }.isInstanceOf(CurrencyMismatchException::class.java)
    }

    private fun cashAccount(balance: String) =
        CashAccount(
            id = AccountId(UUID.fromString("019a7c2b-0000-7000-8000-000000000099")),
            userId = userId,
            accountType = LedgerAccountType.USER_CASH,
            balance = Money.of(balance, "USD"),
            status = AccountStatus.ACTIVE,
            version = 0L,
            updatedAt = now,
        )

    private fun product(
        id: ProductId,
        code: String,
        type: ProductType,
        nav: String,
    ) = InvestmentProduct(
        id = id,
        code = code,
        name = "Test $code",
        productType = type,
        currency = "USD",
        currentNav = BigDecimal(nav),
        minInvestmentAmount = Money.of("10.0000", "USD"),
        feeBps = 10,
        status = ProductStatus.ACTIVE,
        version = 0L,
        updatedAt = now,
    )
}
