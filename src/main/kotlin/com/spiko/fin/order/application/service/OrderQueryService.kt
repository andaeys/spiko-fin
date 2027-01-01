package com.spiko.fin.order.application.service

import com.spiko.fin.order.application.port.`in`.GetOrdersUseCase
import com.spiko.fin.order.application.port.`in`.ListOrdersQuery
import com.spiko.fin.order.application.port.`in`.OrderHistoryItem
import com.spiko.fin.order.application.port.`in`.OrderPage
import com.spiko.fin.order.application.port.out.OrderRepositoryPort
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Read-only query service for paginated investor order history and individual order receipts,
 * using batched product metadata lookup to eliminate N+1 queries.
 */
@Service
class OrderQueryService(
    private val orderRepositoryPort: OrderRepositoryPort,
    private val getProductUseCase: GetProductUseCase,
) : GetOrdersUseCase {
    @Observed(name = "spiko.order.list")
    @Transactional(readOnly = true)
    override fun listOrders(query: ListOrdersQuery): OrderPage {
        validatePagination(query.page, query.size)
        val persistedPage =
            orderRepositoryPort.findByUserId(
                userId = query.userId,
                side = query.side,
                productId = query.productId,
                page = query.page,
                size = query.size,
            )
        val productsById = getProductUseCase.getProductsByIds(persistedPage.items.map { it.productId })
        val items =
            persistedPage.items.map { order ->
                val product =
                    productsById[order.productId]
                        ?: throw ResourceNotFoundException("Product '${order.productId}' not found for order.")
                OrderHistoryItem(
                    order = order,
                    productCode = product.code,
                    productName = product.name,
                    productType = product.productType,
                )
            }
        return OrderPage(
            items = items,
            page = persistedPage.page,
            size = persistedPage.size,
            totalElements = persistedPage.totalElements,
            totalPages = persistedPage.totalPages,
            hasNext = persistedPage.hasNext,
            hasPrevious = persistedPage.hasPrevious,
        )
    }

    @Observed(name = "spiko.order.get")
    @Transactional(readOnly = true)
    override fun getOrder(
        userId: UserId,
        orderId: OrderId,
    ): OrderHistoryItem {
        val order =
            orderRepositoryPort.findByIdAndUserId(orderId, userId)
                ?: throw ResourceNotFoundException("Order '$orderId' not found.")
        val product = getProductUseCase.getProduct(order.productId)
        return OrderHistoryItem(
            order = order,
            productCode = product.code,
            productName = product.name,
            productType = product.productType,
        )
    }

    private fun validatePagination(
        page: Int,
        size: Int,
    ) {
        if (page < 0) {
            throw ValidationException(
                message = "Page index must be non-negative.",
                details = listOf(ErrorDetail(field = "page", reason = "Must be greater than or equal to 0")),
            )
        }
        if (size !in 1..ListOrdersQuery.MAX_SIZE) {
            throw ValidationException(
                message = "Page size must be between 1 and ${ListOrdersQuery.MAX_SIZE}.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "size",
                            reason = "Must be between 1 and ${ListOrdersQuery.MAX_SIZE}",
                        ),
                    ),
            )
        }
    }
}
