package com.spiko.fin.unit.order

import com.spiko.fin.account.application.port.`in`.SettledCashLeg
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementPort
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementResult
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.order.application.port.`in`.BuyOrderCommand
import com.spiko.fin.order.application.port.`in`.SellOrderCommand
import com.spiko.fin.order.application.port.out.OrderRepositoryPort
import com.spiko.fin.order.application.service.OrderExecutionService
import com.spiko.fin.portfolio.application.port.`in`.UpdateHoldingPort
import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.portfolio.domain.SellHoldingResult
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.BelowMinimumAmountException
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ProductNotTradableException
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.idempotency.IdempotentResult
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@DisplayName("OrderExecutionService Unit Tests")
class OrderExecutionServiceTest {
    private val getProductUseCase = mockk<GetProductUseCase>()
    private val tradeCashSettlementPort = mockk<TradeCashSettlementPort>()
    private val updateHoldingPort = mockk<UpdateHoldingPort>()
    private val postLedgerTransactionUseCase = mockk<PostLedgerTransactionUseCase>()
    private val orderRepositoryPort = mockk<OrderRepositoryPort>()
    private val idempotencyService = mockk<IdempotencyService>()
    private val outboxEventPublisher = mockk<OutboxEventPublisher>(relaxed = true)
    private val now = Instant.parse("2027-01-01T02:00:00Z")
    private val clockProvider = mockk<ClockProvider> { every { now() } returns now }
    private val auditLogger = mockk<AuditLogger>(relaxed = true)
    private val fintechMetrics = mockk<FintechMetrics>(relaxed = true)

    private val service =
        OrderExecutionService(
            getProductUseCase = getProductUseCase,
            tradeCashSettlementPort = tradeCashSettlementPort,
            updateHoldingPort = updateHoldingPort,
            postLedgerTransactionUseCase = postLedgerTransactionUseCase,
            orderRepositoryPort = orderRepositoryPort,
            idempotencyService = idempotencyService,
            outboxEventPublisher = outboxEventPublisher,
            clockProvider = clockProvider,
            auditLogger = auditLogger,
            fintechMetrics = fintechMetrics,
        )

    private val userId = UserId(UUID.fromString("019a7c2b-0000-7000-8000-000000000010"))
    private val productId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000103"))
    private val userAccountId = AccountId(UUID.fromString("019a7c2b-0000-7000-8000-000000000099"))
    private val poolAccountId = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000002"))
    private val feeAccountId = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000003"))
    private val ledgerTxId = LedgerTransactionId(UUID.fromString("019a7c2b-0000-7000-8000-000000000777"))

    @BeforeEach
    fun stubExecutePassThrough() {
        every {
            idempotencyService.execute<Any>(any(), any(), any())
        } answers {
            val req = firstArg<IdempotencyRequest>()
            val block = thirdArg<() -> Any>()
            IdempotentResult(body = block(), responseStatus = req.responseStatus, replayed = false)
        }
        every { orderRepositoryPort.save(any()) } answers { firstArg() }
    }

    @Test
    fun `buy executes in canonical lock order with 3 balanced ledger legs and publishes outbox`() {
        val product = sampleProduct(feeBps = 25)
        val ledgerSlot = slot<PostLedgerTransactionCommand>()
        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns mapOf(productId to product)
        every { tradeCashSettlementPort.settleBuy(any()) } returns
            TradeCashSettlementResult(
                userAccount = SettledCashLeg(userAccountId, Money.of("498.7500")),
                investmentPoolAccount = SettledCashLeg(poolAccountId, Money.of("500.0000")),
                feeRevenueAccount = SettledCashLeg(feeAccountId, Money.of("1.2500")),
            )
        every { updateHoldingPort.applyBuy(any()) } returns PortfolioHolding.empty(userId, productId, "USD", now)
        every { postLedgerTransactionUseCase.post(capture(ledgerSlot)) } answers {
            val cmd = firstArg<PostLedgerTransactionCommand>()
            LedgerTransaction.create(cmd.referenceType, cmd.referenceId, cmd.description, cmd.entries, now, ledgerTxId)
        }

        val result =
            service.buy(
                BuyOrderCommand(userId, productId, BigDecimal("500.0000"), "USD", "idem-buy-1"),
            )

        assertThat(result.replayed).isFalse()
        assertThat(result.order.units).isEqualTo(Quantity.of("4.00000000"))
        assertThat(result.order.grossAmount).isEqualTo(Money.of("500.0000"))
        assertThat(result.order.feeAmount).isEqualTo(Money.of("1.2500"))
        assertThat(result.order.netAmount).isEqualTo(Money.of("501.2500"))
        assertThat(result.order.ledgerTransactionId).isEqualTo(ledgerTxId)

        assertThat(ledgerSlot.captured.referenceType).isEqualTo(LedgerReferenceType.BUY)
        assertThat(ledgerSlot.captured.entries).hasSize(3)
        assertThat(ledgerSlot.captured.entries.filter { it.entryType == LedgerEntryType.DEBIT }).hasSize(1)
        assertThat(ledgerSlot.captured.entries.filter { it.entryType == LedgerEntryType.CREDIT }).hasSize(2)

        verify(exactly = 1) { getProductUseCase.getProductsByIds(listOf(productId)) }
        verify(exactly = 0) { getProductUseCase.getProduct(any()) }
        verifyOrder {
            tradeCashSettlementPort.settleBuy(any())
            updateHoldingPort.applyBuy(any())
            postLedgerTransactionUseCase.post(any())
            orderRepositoryPort.save(any())
            outboxEventPublisher.publish(any(), any(), "BuyOrderExecuted", any())
        }
        verify {
            fintechMetrics.recordOrder("BUY", "MUTUAL_FUND", "success", BigDecimal("500.0000"))
        }
    }

    @Test
    fun `buy on zero-fee product posts 2 balanced ledger legs omitting zero fee entry`() {
        val product = sampleProduct(feeBps = 0)
        val ledgerSlot = slot<PostLedgerTransactionCommand>()
        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns mapOf(productId to product)
        every { tradeCashSettlementPort.settleBuy(any()) } returns
            TradeCashSettlementResult(
                userAccount = SettledCashLeg(userAccountId, Money.of("500.0000")),
                investmentPoolAccount = SettledCashLeg(poolAccountId, Money.of("500.0000")),
                feeRevenueAccount = null,
            )
        every { updateHoldingPort.applyBuy(any()) } returns PortfolioHolding.empty(userId, productId, "USD", now)
        every { postLedgerTransactionUseCase.post(capture(ledgerSlot)) } answers {
            val cmd = firstArg<PostLedgerTransactionCommand>()
            LedgerTransaction.create(cmd.referenceType, cmd.referenceId, cmd.description, cmd.entries, now, ledgerTxId)
        }

        val result =
            service.buy(BuyOrderCommand(userId, productId, BigDecimal("500.0000"), null, "idem-buy-zero"))

        assertThat(result.order.feeAmount).isEqualTo(Money.zero("USD"))
        assertThat(ledgerSlot.captured.entries).hasSize(2)
    }

    @Test
    fun `sell executes canonically with 3-leg ledger and returns realized PnL`() {
        val product = sampleProduct(nav = "150.00000000", feeBps = 25)
        val ledgerSlot = slot<PostLedgerTransactionCommand>()
        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns mapOf(productId to product)
        every { tradeCashSettlementPort.settleSell(any()) } returns
            TradeCashSettlementResult(
                userAccount = SettledCashLeg(userAccountId, Money.of("598.5000")),
                investmentPoolAccount = SettledCashLeg(poolAccountId, Money.of("-600.0000")),
                feeRevenueAccount = SettledCashLeg(feeAccountId, Money.of("1.5000")),
            )
        every { updateHoldingPort.applySell(any()) } returns
            SellHoldingResult(
                holding = PortfolioHolding.empty(userId, productId, "USD", now),
                costBasisRemoved = Money.of("500.0000"),
                tradeRealizedPnl = Money.of("98.5000"),
            )
        every { postLedgerTransactionUseCase.post(capture(ledgerSlot)) } answers {
            val cmd = firstArg<PostLedgerTransactionCommand>()
            LedgerTransaction.create(cmd.referenceType, cmd.referenceId, cmd.description, cmd.entries, now, ledgerTxId)
        }

        val result =
            service.sell(SellOrderCommand(userId, productId, BigDecimal("4.00000000"), "idem-sell-1"))

        assertThat(result.realizedPnl).isEqualTo(Money.of("98.5000"))
        assertThat(ledgerSlot.captured.referenceType).isEqualTo(LedgerReferenceType.SELL)
        assertThat(ledgerSlot.captured.entries).hasSize(3)
        verifyOrder {
            tradeCashSettlementPort.settleSell(any())
            updateHoldingPort.applySell(any())
            postLedgerTransactionUseCase.post(any())
            orderRepositoryPort.save(any())
            outboxEventPublisher.publish(any(), any(), "SellOrderExecuted", any())
        }
    }

    @Test
    fun `suspended product, below minimum, and idempotency conflict record failure metrics and rethrow`() {
        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns
            mapOf(productId to sampleProduct(status = ProductStatus.SUSPENDED))
        assertThatThrownBy {
            service.buy(BuyOrderCommand(userId, productId, BigDecimal("100.0000"), "USD", "idem-susp"))
        }.isInstanceOf(ProductNotTradableException::class.java)
        verify { fintechMetrics.recordOrder("BUY", "MUTUAL_FUND", "failure") }

        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns
            mapOf(productId to sampleProduct(minAmount = "100.0000"))
        assertThatThrownBy {
            service.buy(BuyOrderCommand(userId, productId, BigDecimal("50.0000"), "USD", "idem-min"))
        }.isInstanceOf(BelowMinimumAmountException::class.java)

        every { idempotencyService.execute<Any>(any(), any(), any()) } throws IdempotencyKeyConflictException()
        assertThatThrownBy {
            service.sell(SellOrderCommand(userId, productId, BigDecimal("1.00000000"), "idem-conflict"))
        }.isInstanceOf(IdempotencyKeyConflictException::class.java)
        verify { fintechMetrics.recordOrder("SELL", "MUTUAL_FUND", "failure") }
    }

    @Test
    fun `excess decimal precision on direct port calls is rejected before idempotency hashing`() {
        assertThatThrownBy {
            service.buy(BuyOrderCommand(userId, productId, BigDecimal("100.00001"), "USD", "idem-scale-buy"))
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            service.sell(SellOrderCommand(userId, productId, BigDecimal("1.000000001"), "idem-scale-sell"))
        }.isInstanceOf(InvalidAmountException::class.java)

        verify(exactly = 0) { idempotencyService.execute<Any>(any(), any(), any()) }
    }

    private fun sampleProduct(
        nav: String = "125.00000000",
        minAmount: String = "25.0000",
        feeBps: Int = 25,
        status: ProductStatus = ProductStatus.ACTIVE,
    ) = InvestmentProduct(
        id = productId,
        code = "SPIKO-MF-USD",
        name = "Spiko Global Balanced Mutual Fund",
        productType = ProductType.MUTUAL_FUND,
        currency = "USD",
        currentNav = BigDecimal(nav),
        minInvestmentAmount = Money.of(minAmount, "USD"),
        feeBps = feeBps,
        status = status,
        version = 0L,
        updatedAt = now,
    )
}
