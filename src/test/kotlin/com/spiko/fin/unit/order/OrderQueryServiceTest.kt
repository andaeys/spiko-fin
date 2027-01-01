package com.spiko.fin.unit.order

import com.spiko.fin.order.application.port.`in`.ListOrdersQuery
import com.spiko.fin.order.application.port.out.OrderRepositoryPort
import com.spiko.fin.order.application.port.out.PersistedOrderPage
import com.spiko.fin.order.application.service.OrderQueryService
import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderQuote
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@DisplayName("OrderQueryService Unit Tests")
class OrderQueryServiceTest {
    private val orderRepositoryPort = mockk<OrderRepositoryPort>()
    private val getProductUseCase = mockk<GetProductUseCase>()
    private val service = OrderQueryService(orderRepositoryPort, getProductUseCase)

    private val userId = UserId(UUID.fromString("019a7c2b-0000-7000-8000-000000000010"))
    private val productId = ProductId(UUID.fromString("00000000-0000-7000-8000-000000000101"))
    private val orderId = OrderId(UUID.fromString("019a7c2b-0000-7000-8000-000000000555"))
    private val now = Instant.parse("2027-01-01T02:00:00Z")

    private val sampleOrder =
        InvestmentOrder.executed(
            id = orderId,
            userId = userId,
            productId = productId,
            quote =
                OrderQuote(
                    side = OrderSide.BUY,
                    units = Quantity.of("5.00000000"),
                    executedNav = BigDecimal("100.00000000"),
                    grossAmount = Money.of("500.0000"),
                    feeAmount = Money.of("0.5000"),
                    netAmount = Money.of("500.5000"),
                ),
            ledgerTransactionId = LedgerTransactionId.generate(),
            createdAt = now,
        )

    private val sampleProduct =
        InvestmentProduct(
            id = productId,
            code = "SPIKO-MMF-USD",
            name = "Spiko USD Money Market Fund",
            productType = ProductType.MONEY_MARKET,
            currency = "USD",
            currentNav = BigDecimal("100.00000000"),
            minInvestmentAmount = Money.of("10.0000", "USD"),
            feeBps = 10,
            status = ProductStatus.ACTIVE,
            version = 0L,
            updatedAt = now,
        )

    @Test
    fun `listOrders uses single batched product lookup and enriches items`() {
        every {
            orderRepositoryPort.findByUserId(userId, OrderSide.BUY, productId, 0, 20)
        } returns PersistedOrderPage(listOf(sampleOrder), 0, 20, 1L, 1, false, false)
        every { getProductUseCase.getProductsByIds(listOf(productId)) } returns mapOf(productId to sampleProduct)

        val page = service.listOrders(ListOrdersQuery(userId, OrderSide.BUY, productId, 0, 20))

        assertThat(page.items).hasSize(1)
        assertThat(page.items.first().productCode).isEqualTo("SPIKO-MMF-USD")
        verify(exactly = 1) { getProductUseCase.getProductsByIds(listOf(productId)) }
    }

    @Test
    fun `getOrder enforces owner scoping and throws 404 for missing or foreign order`() {
        every { orderRepositoryPort.findByIdAndUserId(orderId, userId) } returns sampleOrder
        every { getProductUseCase.getProduct(productId) } returns sampleProduct

        val item = service.getOrder(userId, orderId)
        assertThat(item.order.id).isEqualTo(orderId)
        assertThat(item.productCode).isEqualTo("SPIKO-MMF-USD")

        every { orderRepositoryPort.findByIdAndUserId(orderId, userId) } returns null
        assertThatThrownBy { service.getOrder(userId, orderId) }.isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `listOrders rejects invalid pagination bounds`() {
        assertThatThrownBy { service.listOrders(ListOrdersQuery(userId, page = -1, size = 20)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { service.listOrders(ListOrdersQuery(userId, page = 0, size = 0)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { service.listOrders(ListOrdersQuery(userId, page = 0, size = 101)) }
            .isInstanceOf(ValidationException::class.java)
    }
}
