package com.spiko.fin.order.application.service

import com.spiko.fin.account.application.port.`in`.SettleBuyCashCommand
import com.spiko.fin.account.application.port.`in`.SettleSellCashCommand
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementPort
import com.spiko.fin.account.application.port.`in`.TradeCashSettlementResult
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.order.application.port.`in`.BuyOrderCommand
import com.spiko.fin.order.application.port.`in`.BuyProductUseCase
import com.spiko.fin.order.application.port.`in`.OrderExecutionResult
import com.spiko.fin.order.application.port.`in`.SellOrderCommand
import com.spiko.fin.order.application.port.`in`.SellProductUseCase
import com.spiko.fin.order.application.port.out.OrderRepositoryPort
import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderQuote
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.order.domain.OrderStatus
import com.spiko.fin.order.domain.PricingCalculator
import com.spiko.fin.portfolio.application.port.`in`.ApplyBuyHoldingCommand
import com.spiko.fin.portfolio.application.port.`in`.ApplySellHoldingCommand
import com.spiko.fin.portfolio.application.port.`in`.UpdateHoldingPort
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.DomainException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Orchestrates atomic, idempotent BUY and SELL execution in strict canonical order:
 * 1. Idempotency claim
 * 2. Product lookup & domain guards
 * 3. Cash account locks & settlement (`cash_accounts`, ascending UUID order)
 * 4. Portfolio holding lock & cost-basis mutation (`portfolio_holdings`)
 * 5. Balanced 3-leg (or 2-leg zero-fee) double-entry ledger posting
 * 6. Immutable order receipt persistence
 * 7. Transactional outbox event, audit log, and business metrics
 */
@Service
@Suppress("LongParameterList")
class OrderExecutionService(
    private val getProductUseCase: GetProductUseCase,
    private val tradeCashSettlementPort: TradeCashSettlementPort,
    private val updateHoldingPort: UpdateHoldingPort,
    private val postLedgerTransactionUseCase: PostLedgerTransactionUseCase,
    private val orderRepositoryPort: OrderRepositoryPort,
    private val idempotencyService: IdempotencyService,
    private val outboxEventPublisher: OutboxEventPublisher,
    private val clockProvider: ClockProvider,
    private val auditLogger: AuditLogger,
    private val fintechMetrics: FintechMetrics,
) : BuyProductUseCase,
    SellProductUseCase {
    @Observed(name = "spiko.order.buy")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun buy(command: BuyOrderCommand): OrderExecutionResult {
        var resolvedProductType = UNKNOWN_PRODUCT_TYPE
        return executeWithFailureTracking(
            userId = command.userId,
            side = OrderSide.BUY,
            idempotencyKey = command.idempotencyKey,
            productTypeProvider = { resolvedProductType },
        ) {
            val normalizedCurrency = command.currency?.let(Money::validateCurrency)
            requireMaxScale(command.amount, FinancialRounding.MONEY_SCALE, "amount")
            val product = loadAuthoritativeProduct(command.productId) { resolvedProductType = it.name }
            val effectiveCurrency = normalizedCurrency ?: product.currency
            val normalizedAmount = Money.of(command.amount, effectiveCurrency).requirePositive("amount")

            val result =
                idempotencyService.execute(
                    request =
                        IdempotencyRequest(
                            userId = command.userId.value,
                            idempotencyKey = command.idempotencyKey,
                            operation = OPERATION_BUY,
                            requestPayload =
                                BuyIdempotencyPayload(
                                    operation = OPERATION_BUY,
                                    productId = command.productId.toString(),
                                    amount = normalizedAmount.toPlainString(),
                                    currency = effectiveCurrency,
                                ),
                            responseStatus = HTTP_CREATED,
                        ),
                    responseType = CachedOrderReceipt::class.java,
                ) {
                    product.requireTradable()
                    executeClaimedBuy(command, product, effectiveCurrency)
                }
            toExecutionResult(result.body, result.replayed)
        }
    }

    @Observed(name = "spiko.order.sell")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun sell(command: SellOrderCommand): OrderExecutionResult {
        var resolvedProductType = UNKNOWN_PRODUCT_TYPE
        return executeWithFailureTracking(
            userId = command.userId,
            side = OrderSide.SELL,
            idempotencyKey = command.idempotencyKey,
            productTypeProvider = { resolvedProductType },
        ) {
            requireMaxScale(command.units, FinancialRounding.UNIT_SCALE, "units")
            val sellUnits = Quantity.of(command.units).requirePositive("units")
            val product = loadAuthoritativeProduct(command.productId) { resolvedProductType = it.name }

            val result =
                idempotencyService.execute(
                    request =
                        IdempotencyRequest(
                            userId = command.userId.value,
                            idempotencyKey = command.idempotencyKey,
                            operation = OPERATION_SELL,
                            requestPayload =
                                SellIdempotencyPayload(
                                    operation = OPERATION_SELL,
                                    productId = command.productId.toString(),
                                    units = sellUnits.toPlainString(),
                                ),
                            responseStatus = HTTP_CREATED,
                        ),
                    responseType = CachedOrderReceipt::class.java,
                ) {
                    product.requireTradable()
                    executeClaimedSell(command.userId, sellUnits, product)
                }
            toExecutionResult(result.body, result.replayed)
        }
    }

    private fun executeClaimedBuy(
        command: BuyOrderCommand,
        product: InvestmentProduct,
        requestedCurrency: String?,
    ): CachedOrderReceipt {
        val grossAmount =
            Money.of(command.amount, requestedCurrency ?: product.currency).requirePositive("amount")
        product.requireMinimumInvestment(grossAmount)
        val quote = PricingCalculator.calculateBuy(grossAmount, product.currentNav, product.feeBps)

        // Lock Step 1: cash_accounts (canonical ascending account_id order)
        val settlement =
            tradeCashSettlementPort.settleBuy(
                SettleBuyCashCommand(
                    userId = command.userId,
                    grossAmount = quote.grossAmount,
                    feeAmount = quote.feeAmount,
                ),
            )
        // Lock Step 2: portfolio_holdings (race-safe first-buy init + FOR UPDATE)
        updateHoldingPort.applyBuy(
            ApplyBuyHoldingCommand(
                userId = command.userId,
                productId = product.id,
                units = quote.units,
                costBasis = quote.netAmount,
            ),
        )

        val order = persistLedgerAndOrder(command.userId, product, quote, settlement)
        publishAndRecordSuccess(order, product, realizedPnl = null)
        return CachedOrderReceipt.from(order, product, realizedPnl = null)
    }

    private fun executeClaimedSell(
        userId: UserId,
        sellUnits: Quantity,
        product: InvestmentProduct,
    ): CachedOrderReceipt {
        val quote = PricingCalculator.calculateSell(sellUnits, product.currentNav, product.feeBps, product.currency)

        // Lock Step 1: cash_accounts (canonical ascending account_id order)
        val settlement =
            tradeCashSettlementPort.settleSell(
                SettleSellCashCommand(
                    userId = userId,
                    grossAmount = quote.grossAmount,
                    feeAmount = quote.feeAmount,
                ),
            )
        // Lock Step 2: portfolio_holdings (FOR UPDATE; insufficient units rolls back Step 1 atomically)
        val sellHoldingResult =
            updateHoldingPort.applySell(
                ApplySellHoldingCommand(
                    userId = userId,
                    productId = product.id,
                    units = quote.units,
                    proceeds = quote.netAmount,
                ),
            )

        val order = persistLedgerAndOrder(userId, product, quote, settlement)
        publishAndRecordSuccess(order, product, realizedPnl = sellHoldingResult.tradeRealizedPnl)
        return CachedOrderReceipt.from(order, product, realizedPnl = sellHoldingResult.tradeRealizedPnl)
    }

    private fun loadAuthoritativeProduct(
        productId: ProductId,
        onLoaded: (ProductType) -> Unit,
    ): InvestmentProduct {
        // Use the batch seam which queries PostgreSQL directly (bypassing the 60s Redis read cache)
        // so order pricing, feeBps, and tradability always reflect authoritative persisted state.
        val product =
            getProductUseCase.getProductsByIds(listOf(productId))[productId]
                ?: throw ResourceNotFoundException("Product '$productId' not found.")
        onLoaded(product.productType)
        return product
    }

    private fun requireMaxScale(
        value: BigDecimal,
        maxScale: Int,
        field: String,
    ) {
        if (value.stripTrailingZeros().scale() > maxScale) {
            throw InvalidAmountException(
                message = "Field '$field' exceeds maximum precision of $maxScale decimal places.",
                details = listOf(ErrorDetail(field = field, reason = "At most $maxScale decimal places allowed")),
            )
        }
    }

    private fun persistLedgerAndOrder(
        userId: UserId,
        product: InvestmentProduct,
        quote: OrderQuote,
        settlement: TradeCashSettlementResult,
    ): InvestmentOrder {
        val orderId = OrderId.generate()
        val referenceType =
            when (quote.side) {
                OrderSide.BUY -> LedgerReferenceType.BUY
                OrderSide.SELL -> LedgerReferenceType.SELL
            }
        val entries = buildLedgerEntries(quote, settlement)
        val ledgerTx =
            postLedgerTransactionUseCase.post(
                PostLedgerTransactionCommand(
                    referenceType = referenceType,
                    referenceId = orderId.value,
                    description = "${quote.side.name} ${quote.units.toPlainString()} units of ${product.code}",
                    entries = entries,
                ),
            )
        val order =
            InvestmentOrder.executed(
                id = orderId,
                userId = userId,
                productId = product.id,
                quote = quote,
                ledgerTransactionId = ledgerTx.id,
                createdAt = clockProvider.now(),
            )
        return orderRepositoryPort.save(order)
    }

    private fun buildLedgerEntries(
        quote: OrderQuote,
        settlement: TradeCashSettlementResult,
    ): List<LedgerEntryDraft> {
        val entries = principalLedgerEntries(quote, settlement).toMutableList()
        val feeLeg = settlement.feeRevenueAccount
        if (feeLeg != null && quote.feeAmount.isPositive()) {
            entries.add(
                LedgerEntryDraft(feeLeg.accountId, LedgerEntryType.CREDIT, quote.feeAmount, feeLeg.balanceAfter),
            )
        }
        return entries
    }

    private fun principalLedgerEntries(
        quote: OrderQuote,
        settlement: TradeCashSettlementResult,
    ): List<LedgerEntryDraft> =
        when (quote.side) {
            OrderSide.BUY ->
                listOf(
                    LedgerEntryDraft(
                        settlement.userAccount.accountId,
                        LedgerEntryType.DEBIT,
                        quote.netAmount,
                        settlement.userAccount.balanceAfter,
                    ),
                    LedgerEntryDraft(
                        settlement.investmentPoolAccount.accountId,
                        LedgerEntryType.CREDIT,
                        quote.grossAmount,
                        settlement.investmentPoolAccount.balanceAfter,
                    ),
                )

            OrderSide.SELL ->
                listOf(
                    LedgerEntryDraft(
                        settlement.investmentPoolAccount.accountId,
                        LedgerEntryType.DEBIT,
                        quote.grossAmount,
                        settlement.investmentPoolAccount.balanceAfter,
                    ),
                    LedgerEntryDraft(
                        settlement.userAccount.accountId,
                        LedgerEntryType.CREDIT,
                        quote.netAmount,
                        settlement.userAccount.balanceAfter,
                    ),
                )
        }

    private fun publishAndRecordSuccess(
        order: InvestmentOrder,
        product: InvestmentProduct,
        realizedPnl: Money?,
    ) {
        publishOrderOutbox(order, product, realizedPnl)
        recordOrderTelemetry(order, product)
    }

    private fun publishOrderOutbox(
        order: InvestmentOrder,
        product: InvestmentProduct,
        realizedPnl: Money?,
    ) {
        val eventType = if (order.side == OrderSide.BUY) EVENT_BUY_EXECUTED else EVENT_SELL_EXECUTED
        val payload =
            buildMap {
                put("orderId", order.id.toString())
                put("userId", order.userId.toString())
                put("productId", order.productId.toString())
                put("productCode", product.code)
                put("side", order.side.name)
                put("units", order.units.toPlainString())
                put("executedNav", order.executedNav.toPlainString())
                put("grossAmount", order.grossAmount.toPlainString())
                put("feeAmount", order.feeAmount.toPlainString())
                put("netAmount", order.netAmount.toPlainString())
                put("currency", order.currency)
                order.ledgerTransactionId?.let { put("ledgerTransactionId", it.toString()) }
                if (realizedPnl != null) {
                    put("realizedPnl", realizedPnl.toPlainString())
                }
                put("executedAt", order.createdAt.toString())
            }
        outboxEventPublisher.publish(
            aggregateType = AGGREGATE_TYPE_ORDER,
            aggregateId = order.id.value,
            eventType = eventType,
            payload = payload,
        )
    }

    private fun recordOrderTelemetry(
        order: InvestmentOrder,
        product: InvestmentProduct,
    ) {
        val volumeUsd = if (order.currency == Money.DEFAULT_CURRENCY) order.grossAmount.amount else null
        fintechMetrics.recordOrder(
            side = order.side.name,
            productType = product.productType.name,
            outcome = OUTCOME_SUCCESS,
            volumeUsd = volumeUsd,
        )
        auditLogger.logFinancialEvent(
            event = auditEventName(order.side),
            outcome = OUTCOME_SUCCESS,
            actorId = order.userId.toString(),
            referenceId = order.id.toString(),
            details =
                mapOf(
                    "productCode" to product.code,
                    "units" to order.units.toPlainString(),
                    "grossAmount" to order.grossAmount.toPlainString(),
                    "feeAmount" to order.feeAmount.toPlainString(),
                    "netAmount" to order.netAmount.toPlainString(),
                    "currency" to order.currency,
                ),
        )
    }

    private fun executeWithFailureTracking(
        userId: UserId,
        side: OrderSide,
        idempotencyKey: String?,
        productTypeProvider: () -> String,
        action: () -> OrderExecutionResult,
    ): OrderExecutionResult =
        try {
            action()
        } catch (ex: DomainException) {
            fintechMetrics.recordOrder(
                side = side.name,
                productType = productTypeProvider(),
                outcome = OUTCOME_FAILURE,
            )
            val sanitizedRef =
                idempotencyKey
                    ?.replace(CONTROL_CHAR_REGEX, "")
                    ?.take(MAX_KEY_PREVIEW_LENGTH)
                    ?: "missing"
            auditLogger.logFinancialEvent(
                event = auditEventName(side),
                outcome = OUTCOME_FAILURE,
                actorId = userId.toString(),
                referenceId = sanitizedRef,
                details = mapOf("errorCode" to ex.errorCode.name, "side" to side.name),
            )
            throw ex
        }

    private fun auditEventName(side: OrderSide): String =
        if (side == OrderSide.BUY) AUDIT_BUY_ORDER else AUDIT_SELL_ORDER

    private fun toExecutionResult(
        receipt: CachedOrderReceipt,
        replayed: Boolean,
    ): OrderExecutionResult {
        val order =
            InvestmentOrder(
                id = OrderId(receipt.orderId),
                userId = UserId(receipt.userId),
                productId = ProductId(receipt.productId),
                side = OrderSide.valueOf(receipt.side),
                units = Quantity.of(receipt.units),
                executedNav = receipt.executedNav,
                grossAmount = Money.of(receipt.grossAmount, receipt.currency),
                feeAmount = Money.of(receipt.feeAmount, receipt.currency),
                netAmount = Money.of(receipt.netAmount, receipt.currency),
                status = OrderStatus.valueOf(receipt.status),
                ledgerTransactionId = receipt.ledgerTransactionId?.let(::LedgerTransactionId),
                createdAt = receipt.createdAt,
            )
        return OrderExecutionResult(
            order = order,
            productCode = receipt.productCode,
            productName = receipt.productName,
            productType = ProductType.valueOf(receipt.productType),
            realizedPnl = receipt.realizedPnl?.let { Money.of(it, receipt.currency) },
            replayed = replayed,
        )
    }

    internal data class BuyIdempotencyPayload(
        val operation: String,
        val productId: String,
        val amount: String,
        val currency: String?,
    )

    internal data class SellIdempotencyPayload(
        val operation: String,
        val productId: String,
        val units: String,
    )

    internal data class CachedOrderReceipt(
        val orderId: UUID,
        val userId: UUID,
        val productId: UUID,
        val productCode: String,
        val productName: String,
        val productType: String,
        val side: String,
        val units: BigDecimal,
        val executedNav: BigDecimal,
        val grossAmount: BigDecimal,
        val feeAmount: BigDecimal,
        val netAmount: BigDecimal,
        val currency: String,
        val status: String,
        val ledgerTransactionId: UUID?,
        val realizedPnl: BigDecimal?,
        val createdAt: Instant,
    ) {
        companion object {
            fun from(
                order: InvestmentOrder,
                product: InvestmentProduct,
                realizedPnl: Money?,
            ): CachedOrderReceipt =
                CachedOrderReceipt(
                    orderId = order.id.value,
                    userId = order.userId.value,
                    productId = order.productId.value,
                    productCode = product.code,
                    productName = product.name,
                    productType = product.productType.name,
                    side = order.side.name,
                    units = order.units.units,
                    executedNav = order.executedNav,
                    grossAmount = order.grossAmount.amount,
                    feeAmount = order.feeAmount.amount,
                    netAmount = order.netAmount.amount,
                    currency = order.currency,
                    status = order.status.name,
                    ledgerTransactionId = order.ledgerTransactionId?.value,
                    realizedPnl = realizedPnl?.amount,
                    createdAt = order.createdAt,
                )
        }
    }

    companion object {
        private const val HTTP_CREATED = 201
        private const val OPERATION_BUY = "order_buy"
        private const val OPERATION_SELL = "order_sell"
        private const val AGGREGATE_TYPE_ORDER = "INVESTMENT_ORDER"
        private const val EVENT_BUY_EXECUTED = "BuyOrderExecuted"
        private const val EVENT_SELL_EXECUTED = "SellOrderExecuted"
        private const val AUDIT_BUY_ORDER = "ORDER_BUY"
        private const val AUDIT_SELL_ORDER = "ORDER_SELL"
        private const val OUTCOME_SUCCESS = "success"
        private const val OUTCOME_FAILURE = "failure"
        private const val UNKNOWN_PRODUCT_TYPE = "UNKNOWN"
        private const val MAX_KEY_PREVIEW_LENGTH = 64
        private val CONTROL_CHAR_REGEX = Regex("[\\r\\n\\t\\p{Cntrl}]")
    }
}
