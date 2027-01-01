package com.spiko.fin.portfolio.adapter.out.persistence

import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * JPA entity mapped to the `portfolio_holdings` table (Flyway V5, hardened in V7).
 */
@Entity
@Table(name = "portfolio_holdings")
@Suppress("LongParameterList")
class PortfolioHoldingJpaEntity(
    id: UUID,
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Column(name = "product_id", nullable = false, updatable = false)
    val productId: UUID,
    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    val currency: String = Money.DEFAULT_CURRENCY,
    @Column(name = "units", nullable = false, precision = 19, scale = 8)
    var units: BigDecimal,
    @Column(name = "avg_cost_basis", nullable = false, precision = 19, scale = 8)
    var avgCostBasis: BigDecimal,
    @Column(name = "total_cost_basis", nullable = false, precision = 19, scale = 4)
    var totalCostBasis: BigDecimal,
    @Column(name = "realized_pnl", nullable = false, precision = 19, scale = 4)
    var realizedPnl: BigDecimal,
    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0L,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    fun toDomain(overrideCurrency: String = currency): PortfolioHolding =
        PortfolioHolding(
            id = HoldingId(id),
            userId = UserId(userId),
            productId = ProductId(productId),
            units = Quantity.of(units),
            avgCostBasis = FinancialRounding.roundPrice(avgCostBasis),
            totalCostBasis = Money.of(totalCostBasis, overrideCurrency),
            realizedPnl = Money.of(realizedPnl, overrideCurrency),
            version = version,
            updatedAt = updatedAt,
        )

    companion object {
        fun fromDomain(
            holding: PortfolioHolding,
            isNew: Boolean = true,
        ): PortfolioHoldingJpaEntity =
            PortfolioHoldingJpaEntity(
                id = holding.id.value,
                userId = holding.userId.value,
                productId = holding.productId.value,
                currency = holding.currency,
                units = holding.units.units,
                avgCostBasis = holding.avgCostBasis,
                totalCostBasis = holding.totalCostBasis.amount,
                realizedPnl = holding.realizedPnl.amount,
                version = holding.version,
                updatedAt = holding.updatedAt,
                isNewRecord = isNew,
            )
    }
}
