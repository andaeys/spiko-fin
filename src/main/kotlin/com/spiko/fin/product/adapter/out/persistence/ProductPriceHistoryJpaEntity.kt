package com.spiko.fin.product.adapter.out.persistence

import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Append-only JPA entity mapped to the `product_price_history` table (Flyway V4).
 */
@Entity
@Table(name = "product_price_history")
class ProductPriceHistoryJpaEntity(
    id: UUID,
    @Column(name = "product_id", nullable = false, updatable = false)
    val productId: UUID,
    @Column(name = "nav_price", nullable = false, updatable = false, precision = 19, scale = 8)
    val navPrice: BigDecimal,
    @Column(name = "effective_at", nullable = false, updatable = false)
    val effectiveAt: Instant,
) : PersistableUuidEntity(id = id, isNewRecord = true) {
    fun toDomain(): ProductPricePoint =
        ProductPricePoint(
            id = id,
            productId = ProductId(productId),
            navPrice = FinancialRounding.roundPrice(navPrice),
            effectiveAt = effectiveAt,
        )

    companion object {
        fun fromDomain(point: ProductPricePoint): ProductPriceHistoryJpaEntity =
            ProductPriceHistoryJpaEntity(
                id = point.id,
                productId = point.productId.value,
                navPrice = point.navPrice,
                effectiveAt = point.effectiveAt,
            )
    }
}
