package com.spiko.fin.order.adapter.out.persistence

import com.spiko.fin.order.application.port.out.OrderRepositoryPort
import com.spiko.fin.order.application.port.out.PersistedOrderPage
import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component

/**
 * JPA outbound persistence adapter for immutable investment orders.
 */
@Component
class OrderPersistenceAdapter(
    private val investmentOrderJpaRepository: InvestmentOrderJpaRepository,
) : OrderRepositoryPort {
    override fun save(order: InvestmentOrder): InvestmentOrder =
        investmentOrderJpaRepository.save(InvestmentOrderJpaEntity.fromDomain(order)).toDomain()

    override fun findByIdAndUserId(
        orderId: OrderId,
        userId: UserId,
    ): InvestmentOrder? = investmentOrderJpaRepository.findByIdAndUserId(orderId.value, userId.value)?.toDomain()

    override fun findByUserId(
        userId: UserId,
        side: OrderSide?,
        productId: ProductId?,
        page: Int,
        size: Int,
    ): PersistedOrderPage {
        val result =
            investmentOrderJpaRepository.findFiltered(
                userId = userId.value,
                side = side,
                productId = productId?.value,
                pageable = PageRequest.of(page, size),
            )
        return PersistedOrderPage(
            items = result.content.map { it.toDomain() },
            page = result.number,
            size = result.size,
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            hasNext = result.hasNext(),
            hasPrevious = result.hasPrevious(),
        )
    }
}
