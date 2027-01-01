package com.spiko.fin.portfolio.application.port.out

import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import java.time.Instant

/**
 * Outbound persistence port for investor portfolio holdings and race-safe row locking.
 */
interface HoldingRepositoryPort {
    fun findAllByUserId(userId: UserId): List<PortfolioHolding>

    fun findByUserIdAndProductId(
        userId: UserId,
        productId: ProductId,
    ): PortfolioHolding?

    fun findUnitsByUserIdAndProductId(
        userId: UserId,
        productId: ProductId,
    ): Quantity?

    fun ensureRowExistsAndLock(
        userId: UserId,
        productId: ProductId,
        currency: String,
        now: Instant,
    ): PortfolioHolding

    fun findByUserIdAndProductIdForUpdate(
        userId: UserId,
        productId: ProductId,
        currency: String,
    ): PortfolioHolding?

    fun save(holding: PortfolioHolding): PortfolioHolding
}
