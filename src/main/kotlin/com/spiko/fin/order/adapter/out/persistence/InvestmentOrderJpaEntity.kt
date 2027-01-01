package com.spiko.fin.order.adapter.out.persistence

import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.order.domain.OrderStatus
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Immutable JPA entity mapped to `investment_orders` (Flyway V5).
 */
@Entity
@Table(name = "investment_orders")
@Suppress("LongParameterList")
class InvestmentOrderJpaEntity(
    id: UUID,
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Column(name = "product_id", nullable = false, updatable = false)
    val productId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(name = "side", nullable = false, updatable = false, length = 10)
    val side: OrderSide,
    @Column(name = "units", nullable = false, updatable = false, precision = 19, scale = 8)
    val units: BigDecimal,
    @Column(name = "executed_nav", nullable = false, updatable = false, precision = 19, scale = 8)
    val executedNav: BigDecimal,
    @Column(name = "gross_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    val grossAmount: BigDecimal,
    @Column(name = "fee_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    val feeAmount: BigDecimal,
    @Column(name = "net_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    val netAmount: BigDecimal,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, updatable = false, length = 20)
    val status: OrderStatus,
    @Column(name = "ledger_tx_id", nullable = true, updatable = false)
    val ledgerTransactionId: UUID?,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : PersistableUuidEntity(id = id, isNewRecord = true) {
    fun toDomain(): InvestmentOrder =
        InvestmentOrder(
            id = OrderId(id),
            userId = UserId(userId),
            productId = ProductId(productId),
            side = side,
            units = Quantity.of(units),
            executedNav = FinancialRounding.roundPrice(executedNav),
            grossAmount = Money.of(grossAmount, currency),
            feeAmount = Money.of(feeAmount, currency),
            netAmount = Money.of(netAmount, currency),
            status = status,
            ledgerTransactionId = ledgerTransactionId?.let(::LedgerTransactionId),
            createdAt = createdAt,
        )

    companion object {
        fun fromDomain(order: InvestmentOrder): InvestmentOrderJpaEntity =
            InvestmentOrderJpaEntity(
                id = order.id.value,
                userId = order.userId.value,
                productId = order.productId.value,
                side = order.side,
                units = order.units.units,
                executedNav = order.executedNav,
                grossAmount = order.grossAmount.amount,
                feeAmount = order.feeAmount.amount,
                netAmount = order.netAmount.amount,
                currency = order.currency,
                status = order.status,
                ledgerTransactionId = order.ledgerTransactionId?.value,
                createdAt = order.createdAt,
            )
    }
}
