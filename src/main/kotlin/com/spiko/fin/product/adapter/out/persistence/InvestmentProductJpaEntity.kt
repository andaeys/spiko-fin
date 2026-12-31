package com.spiko.fin.product.adapter.out.persistence

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * JPA entity mapped to the `investment_products` table (Flyway V4).
 */
@Entity
@Table(name = "investment_products")
@Suppress("LongParameterList")
class InvestmentProductJpaEntity(
    id: UUID,
    @Column(name = "code", nullable = false, unique = true, updatable = false, length = 64)
    val code: String,
    @Column(name = "name", nullable = false, length = 255)
    var name: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "product_type", nullable = false, length = 32)
    var productType: ProductType,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "current_nav", nullable = false, precision = 19, scale = 8)
    var currentNav: BigDecimal,
    @Column(name = "min_investment_amount", nullable = false, precision = 19, scale = 4)
    var minInvestmentAmount: BigDecimal,
    @Column(name = "fee_bps", nullable = false)
    var feeBps: Int,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: ProductStatus,
    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0L,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    fun toDomain(): InvestmentProduct =
        InvestmentProduct(
            id = ProductId(id),
            code = code,
            name = name,
            productType = productType,
            currency = currency,
            currentNav = FinancialRounding.roundPrice(currentNav),
            minInvestmentAmount = Money.of(minInvestmentAmount, currency),
            feeBps = feeBps,
            status = status,
            version = version,
            updatedAt = updatedAt,
        )

    companion object {
        fun fromDomain(
            product: InvestmentProduct,
            isNew: Boolean = true,
        ): InvestmentProductJpaEntity =
            InvestmentProductJpaEntity(
                id = product.id.value,
                code = product.code,
                name = product.name,
                productType = product.productType,
                currency = product.currency,
                currentNav = product.currentNav,
                minInvestmentAmount = product.minInvestmentAmount.amount,
                feeBps = product.feeBps,
                status = product.status,
                version = product.version,
                updatedAt = product.updatedAt,
                isNewRecord = isNew,
            )
    }
}
