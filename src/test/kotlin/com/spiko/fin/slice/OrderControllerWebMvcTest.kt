package com.spiko.fin.slice

import com.spiko.fin.order.adapter.`in`.web.OrderController
import com.spiko.fin.order.application.port.`in`.BuyOrderCommand
import com.spiko.fin.order.application.port.`in`.BuyProductUseCase
import com.spiko.fin.order.application.port.`in`.GetOrdersUseCase
import com.spiko.fin.order.application.port.`in`.ListOrdersQuery
import com.spiko.fin.order.application.port.`in`.OrderExecutionResult
import com.spiko.fin.order.application.port.`in`.OrderHistoryItem
import com.spiko.fin.order.application.port.`in`.OrderPage
import com.spiko.fin.order.application.port.`in`.SellOrderCommand
import com.spiko.fin.order.application.port.`in`.SellProductUseCase
import com.spiko.fin.order.domain.InvestmentOrder
import com.spiko.fin.order.domain.OrderQuote
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.BelowMinimumAmountException
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.LockContentionException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ProductNotTradableException
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.idempotency.IdempotencyService
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [OrderController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    OrderControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("OrderController WebMvc Slice Tests")
class OrderControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var buyProductUseCase: BuyProductUseCase

    @Autowired
    private lateinit var sellProductUseCase: SellProductUseCase

    @Autowired
    private lateinit var getOrdersUseCase: GetOrdersUseCase

    private val investorUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
    private val productUuid = UUID.fromString("00000000-0000-7000-8000-000000000101")
    private val orderUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-9f2e3a4b5c6d")
    private val ledgerTxUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-8f2e3a4b5c6d")
    private val fixedInstant = Instant.parse("2027-01-01T02:00:00Z")

    @BeforeEach
    fun resetMocks() {
        clearAllMocks()
    }

    @Test
    fun `unauthenticated requests receive 401 and ADMIN or AUDITOR receive 403`() {
        mockMvc.get("/api/v1/orders").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("UNAUTHORIZED") }
        }
        mockMvc
            .post("/api/v1/orders/buy") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","amount":"100.00"}"""
            }.andExpect { status { isUnauthorized() } }

        listOf("ADMIN", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/orders") { with(roleJwt(investorUuid, role)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
            mockMvc
                .post("/api/v1/orders/sell") {
                    with(roleJwt(investorUuid, role))
                    header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k-$role")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"productId":"$productUuid","units":"1.00000000"}"""
                }.andExpect { status { isForbidden() } }
        }
    }

    @Test
    fun `POST buy returns 201 Created with plain-string decimals and Idempotency-Replayed header on replay`() {
        val commandSlot = slot<BuyOrderCommand>()
        val order = sampleOrder(OrderSide.BUY, "5.00000000", "500.0000", "0.5000", "500.5000")
        every { buyProductUseCase.buy(capture(commandSlot)) } returns
            OrderExecutionResult(
                order = order,
                productCode = "SPIKO-MMF-USD",
                productName = "Spiko USD Money Market Fund",
                productType = ProductType.MONEY_MARKET,
                replayed = true,
            )

        mockMvc
            .post("/api/v1/orders/buy") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "idem-buy-1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","amount":"500.00","currency":"USD"}"""
            }.andExpect {
                status { isCreated() }
                header { string(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true") }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.orderId") { value(orderUuid.toString()) }
                jsonPath("$.data.side") { value("BUY") }
                jsonPath("$.data.units") { value("5.00000000") }
                jsonPath("$.data.grossAmount") { value("500.0000") }
                jsonPath("$.data.feeAmount") { value("0.5000") }
                jsonPath("$.data.netAmount") { value("500.5000") }
                jsonPath("$.data.replayed") { value(true) }
            }

        assertThat(commandSlot.captured.userId).isEqualTo(UserId(investorUuid))
        assertThat(commandSlot.captured.idempotencyKey).isEqualTo("idem-buy-1")
    }

    @Test
    fun `POST sell returns 201 Created including realizedPnl`() {
        val commandSlot = slot<SellOrderCommand>()
        val order = sampleOrder(OrderSide.SELL, "2.00000000", "240.0000", "0.2400", "239.7600")
        every { sellProductUseCase.sell(capture(commandSlot)) } returns
            OrderExecutionResult(
                order = order,
                productCode = "SPIKO-MMF-USD",
                productName = "Spiko USD Money Market Fund",
                productType = ProductType.MONEY_MARKET,
                realizedPnl = Money.of("39.5600", "USD"),
                replayed = false,
            )

        mockMvc
            .post("/api/v1/orders/sell") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "idem-sell-1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","units":"2.00000000"}"""
            }.andExpect {
                status { isCreated() }
                jsonPath("$.data.side") { value("SELL") }
                jsonPath("$.data.realizedPnl") { value("39.5600") }
                jsonPath("$.data.replayed") { value(false) }
            }

        assertThat(commandSlot.captured.userId).isEqualTo(UserId(investorUuid))
    }

    @Test
    fun `missing or blank Idempotency-Key and invalid request fields return 400`() {
        mockMvc
            .post("/api/v1/orders/buy") {
                with(roleJwt(investorUuid, "INVESTOR"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","amount":"100.00"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/orders/buy") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "   ")
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","amount":"100.00"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/orders/buy") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k-bad-amt")
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","amount":"0","currency":"US"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }

        mockMvc
            .post("/api/v1/orders/sell") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k-bad-units")
                contentType = MediaType.APPLICATION_JSON
                content = """{"productId":"$productUuid","units":"0.000000001"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `domain and lock errors map to expected 409 and 422 ApiResponse error codes`() {
        val cases =
            listOf(
                InsufficientFundsException() to Pair(422, "INSUFFICIENT_FUNDS"),
                InsufficientHoldingsException() to Pair(422, "INSUFFICIENT_HOLDINGS"),
                ProductNotTradableException() to Pair(422, "PRODUCT_NOT_TRADABLE"),
                BelowMinimumAmountException() to Pair(422, "BELOW_MINIMUM_AMOUNT"),
                IdempotencyKeyConflictException() to Pair(422, "IDEMPOTENCY_KEY_CONFLICT"),
                LockContentionException() to Pair(409, "LOCK_CONTENTION"),
            )

        cases.forEachIndexed { idx, (exception, expected) ->
            every { buyProductUseCase.buy(any()) } throws exception
            mockMvc
                .post("/api/v1/orders/buy") {
                    with(roleJwt(investorUuid, "INVESTOR"))
                    header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k-err-$idx")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"productId":"$productUuid","amount":"100.00"}"""
                }.andExpect {
                    status { isEqualTo(expected.first) }
                    jsonPath("$.error.code") { value(expected.second) }
                }
        }
    }

    @Test
    fun `GET orders populates pagination in data and meta and GET order handles 404`() {
        val querySlot = slot<ListOrdersQuery>()
        val order = sampleOrder(OrderSide.BUY, "5.00000000", "500.0000", "0.5000", "500.5000")
        val item = OrderHistoryItem(order, "SPIKO-MMF-USD", "Spiko USD Money Market Fund", ProductType.MONEY_MARKET)
        every { getOrdersUseCase.listOrders(capture(querySlot)) } returns
            OrderPage(listOf(item), 1, 10, 15L, 2, false, true)
        every { getOrdersUseCase.getOrder(UserId(investorUuid), OrderId(orderUuid)) } returns item

        mockMvc
            .get("/api/v1/orders?side=BUY&productId=$productUuid&page=1&size=10") {
                with(roleJwt(investorUuid, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.items[0].orderId") { value(orderUuid.toString()) }
                jsonPath("$.data.pagination.totalElements") { value(15) }
                jsonPath("$.meta.pagination.page") { value(1) }
                jsonPath("$.meta.pagination.hasPrevious") { value(true) }
            }

        assertThat(querySlot.captured.side).isEqualTo(OrderSide.BUY)
        assertThat(querySlot.captured.productId).isEqualTo(ProductId(productUuid))

        mockMvc
            .get("/api/v1/orders/$orderUuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.productCode") { value("SPIKO-MMF-USD") }
            }

        every { getOrdersUseCase.getOrder(UserId(investorUuid), OrderId(orderUuid)) } throws ResourceNotFoundException()
        mockMvc
            .get("/api/v1/orders/$orderUuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
            }

        mockMvc
            .get("/api/v1/orders/not-a-uuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }
    }

    private fun sampleOrder(
        side: OrderSide,
        units: String,
        gross: String,
        fee: String,
        net: String,
    ) = InvestmentOrder.executed(
        id = OrderId(orderUuid),
        userId = UserId(investorUuid),
        productId = ProductId(productUuid),
        quote =
            OrderQuote(
                side = side,
                units = Quantity.of(units),
                executedNav = BigDecimal("100.00000000"),
                grossAmount = Money.of(gross, "USD"),
                feeAmount = Money.of(fee, "USD"),
                netAmount = Money.of(net, "USD"),
            ),
        ledgerTransactionId = LedgerTransactionId(ledgerTxUuid),
        createdAt = fixedInstant,
    )

    private fun roleJwt(
        userId: UUID,
        role: String,
    ) = jwt()
        .jwt { builder ->
            builder
                .subject(userId.toString())
                .jti("jti-$role")
                .claim("roles", listOf(role))
                .expiresAt(fixedInstant.plusSeconds(900))
        }.authorities(SimpleGrantedAuthority("ROLE_$role"))
}

@TestConfiguration
class OrderControllerSliceConfig {
    @Bean
    fun buyProductUseCase(): BuyProductUseCase = mockk()

    @Bean
    fun sellProductUseCase(): SellProductUseCase = mockk()

    @Bean
    fun getOrdersUseCase(): GetOrdersUseCase = mockk()
}
