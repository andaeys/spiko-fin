package com.spiko.fin.portfolio.application.service

import com.spiko.fin.account.application.port.`in`.GetAccountBalanceUseCase
import com.spiko.fin.portfolio.application.port.`in`.ApplyBuyHoldingCommand
import com.spiko.fin.portfolio.application.port.`in`.ApplySellHoldingCommand
import com.spiko.fin.portfolio.application.port.`in`.GetPortfolioUseCase
import com.spiko.fin.portfolio.application.port.`in`.UpdateHoldingPort
import com.spiko.fin.portfolio.application.port.out.HoldingRepositoryPort
import com.spiko.fin.portfolio.domain.HoldingValuation
import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.portfolio.domain.PortfolioSummary
import com.spiko.fin.portfolio.domain.SellHoldingResult
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.shared.domain.CanonicalLockOrder
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.HoldingLockKey
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Application service providing zero-N+1 mark-to-market portfolio valuation
 * and canonically locked holding position mutations for order execution.
 */
@Service
class PortfolioService(
    private val holdingRepositoryPort: HoldingRepositoryPort,
    private val getAccountBalanceUseCase: GetAccountBalanceUseCase,
    private val getProductUseCase: GetProductUseCase,
    private val clockProvider: ClockProvider,
) : GetPortfolioUseCase,
    UpdateHoldingPort {
    @Observed(name = "spiko.portfolio.summary")
    @Transactional(readOnly = true)
    override fun getPortfolio(
        userId: UserId,
        currency: String,
    ): PortfolioSummary {
        val normalizedCurrency = Money.validateCurrency(currency)
        val cashAccount = getAccountBalanceUseCase.getUserCashAccount(userId, normalizedCurrency)
        val rawHoldings = holdingRepositoryPort.findAllByUserId(userId)
        val productsById = getProductUseCase.getProductsByIds(rawHoldings.map { it.productId })

        val valuations =
            rawHoldings.mapNotNull { holding ->
                val product = productsById[holding.productId]
                if (product == null || product.currency != normalizedCurrency) {
                    null
                } else {
                    HoldingValuation.calculate(holding.withCurrency(product.currency), product)
                }
            }

        return PortfolioSummary.assemble(
            userId = userId,
            cashBalance = cashAccount.balance,
            allValuations = valuations,
            valuedAt = clockProvider.now(),
        )
    }

    @Observed(name = "spiko.portfolio.holding")
    @Transactional(readOnly = true)
    override fun getHolding(
        userId: UserId,
        productId: ProductId,
    ): HoldingValuation {
        val holding =
            holdingRepositoryPort.findByUserIdAndProductId(userId, productId)
                ?: throw ResourceNotFoundException("Holding not found for product '$productId'.")
        val product = getProductUseCase.getProduct(productId)
        return HoldingValuation.calculate(holding.withCurrency(product.currency), product)
    }

    @Observed(name = "spiko.portfolio.holding-units")
    @Transactional(readOnly = true)
    override fun findHoldingUnitsOrNull(
        userId: UserId,
        productId: ProductId,
    ): Quantity? = holdingRepositoryPort.findByUserIdAndProductId(userId, productId)?.units

    @Observed(name = "spiko.portfolio.apply-buy")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun applyBuy(command: ApplyBuyHoldingCommand): PortfolioHolding {
        val key = CanonicalLockOrder.orderHoldingKeys(listOf(HoldingLockKey(command.userId, command.productId))).first()
        val now = clockProvider.now()
        val lockedHolding =
            holdingRepositoryPort.ensureRowExistsAndLock(
                userId = key.userId,
                productId = key.productId,
                currency = command.costBasis.currency,
                now = now,
            )
        val updated = lockedHolding.applyBuy(command.units, command.costBasis, now)
        return holdingRepositoryPort.save(updated)
    }

    @Observed(name = "spiko.portfolio.apply-sell")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun applySell(command: ApplySellHoldingCommand): SellHoldingResult {
        val key = CanonicalLockOrder.orderHoldingKeys(listOf(HoldingLockKey(command.userId, command.productId))).first()
        val lockedHolding =
            holdingRepositoryPort.findByUserIdAndProductIdForUpdate(
                userId = key.userId,
                productId = key.productId,
                currency = command.proceeds.currency,
            ) ?: throw InsufficientHoldingsException(
                details =
                    listOf(
                        ErrorDetail(
                            field = "units",
                            reason = "No holding found for product '${key.productId}'",
                        ),
                    ),
            )
        val result = lockedHolding.applySell(command.units, command.proceeds, clockProvider.now())
        val savedHolding = holdingRepositoryPort.save(result.holding)
        return result.copy(holding = savedHolding)
    }
}
