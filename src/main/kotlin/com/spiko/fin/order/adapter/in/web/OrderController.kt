package com.spiko.fin.order.adapter.`in`.web

import com.spiko.fin.order.application.port.`in`.BuyOrderCommand
import com.spiko.fin.order.application.port.`in`.BuyProductUseCase
import com.spiko.fin.order.application.port.`in`.GetOrdersUseCase
import com.spiko.fin.order.application.port.`in`.ListOrdersQuery
import com.spiko.fin.order.application.port.`in`.OrderExecutionResult
import com.spiko.fin.order.application.port.`in`.SellOrderCommand
import com.spiko.fin.order.application.port.`in`.SellProductUseCase
import com.spiko.fin.order.domain.OrderSide
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.OrderId
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import com.spiko.fin.shared.web.PageResponse
import com.spiko.fin.shared.web.PaginationMeta
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * REST adapter exposing idempotent BUY/SELL order execution and paginated order history.
 */
@RestController
@RequestMapping("/api/v1/orders")
@Tag(name = "Orders", description = "Atomic investment order execution and history")
class OrderController(
    private val buyProductUseCase: BuyProductUseCase,
    private val sellProductUseCase: SellProductUseCase,
    private val getOrdersUseCase: GetOrdersUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @PostMapping("/buy")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Purchase units of an investment product idempotently")
    fun buy(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestHeader(IdempotencyService.HEADER_IDEMPOTENCY_KEY) idempotencyKey: String,
        @Valid @RequestBody request: BuyOrderRequest,
    ): ResponseEntity<ApiResponse<OrderExecutionResponse>> {
        val validatedKey = IdempotencyService.validateKey(idempotencyKey)
        val productId = requireField(request.productId, "productId", "Product ID is required")
        val amount = requireField(request.amount, "amount", "Amount is required")
        val result =
            buyProductUseCase.buy(
                BuyOrderCommand(
                    userId = currentUser.userId,
                    productId = ProductId(productId),
                    amount = amount,
                    currency = request.currency,
                    idempotencyKey = validatedKey,
                ),
            )
        return buildExecutionResponse(result)
    }

    @PostMapping("/sell")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Redeem units of an investment product idempotently")
    fun sell(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestHeader(IdempotencyService.HEADER_IDEMPOTENCY_KEY) idempotencyKey: String,
        @Valid @RequestBody request: SellOrderRequest,
    ): ResponseEntity<ApiResponse<OrderExecutionResponse>> {
        val validatedKey = IdempotencyService.validateKey(idempotencyKey)
        val productId = requireField(request.productId, "productId", "Product ID is required")
        val units = requireField(request.units, "units", "Units is required")
        val result =
            sellProductUseCase.sell(
                SellOrderCommand(
                    userId = currentUser.userId,
                    productId = ProductId(productId),
                    units = units,
                    idempotencyKey = validatedKey,
                ),
            )
        return buildExecutionResponse(result)
    }

    @GetMapping
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "List paginated investment order history for the authenticated investor")
    fun listOrders(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestParam(required = false) side: OrderSide? = null,
        @RequestParam(required = false) productId: UUID? = null,
        @RequestParam(defaultValue = "0") page: Int = ListOrdersQuery.DEFAULT_PAGE,
        @RequestParam(defaultValue = "20") size: Int = ListOrdersQuery.DEFAULT_SIZE,
    ): ResponseEntity<ApiResponse<PageResponse<OrderHistoryItemResponse>>> {
        val orderPage =
            getOrdersUseCase.listOrders(
                ListOrdersQuery(
                    userId = currentUser.userId,
                    side = side,
                    productId = productId?.let(::ProductId),
                    page = page,
                    size = size,
                ),
            )
        val paginationMeta =
            PaginationMeta(
                page = orderPage.page,
                size = orderPage.size,
                totalElements = orderPage.totalElements,
                totalPages = orderPage.totalPages,
                hasNext = orderPage.hasNext,
                hasPrevious = orderPage.hasPrevious,
            )
        return ResponseEntity.ok(
            ApiResponse.ok(
                data =
                    PageResponse(
                        items = orderPage.items.map(OrderHistoryItemResponse::from),
                        pagination = paginationMeta,
                    ),
                meta = responseWriter.buildMeta(pagination = paginationMeta),
            ),
        )
    }

    @GetMapping("/{orderId}")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Retrieve an executed investment order belonging to the authenticated investor")
    fun getOrder(
        @CurrentUser currentUser: AuthenticatedUser,
        @PathVariable orderId: UUID,
    ): ResponseEntity<ApiResponse<OrderHistoryItemResponse>> {
        val item = getOrdersUseCase.getOrder(currentUser.userId, OrderId(orderId))
        return ResponseEntity.ok(
            ApiResponse.ok(OrderHistoryItemResponse.from(item), responseWriter.buildMeta()),
        )
    }

    private fun buildExecutionResponse(
        result: OrderExecutionResult,
    ): ResponseEntity<ApiResponse<OrderExecutionResponse>> {
        val builder = ResponseEntity.status(HttpStatus.CREATED)
        if (result.replayed) {
            builder.header(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true")
        }
        return builder.body(
            ApiResponse.ok(OrderExecutionResponse.from(result), responseWriter.buildMeta()),
        )
    }

    private fun <T : Any> requireField(
        value: T?,
        field: String,
        reason: String,
    ): T =
        value ?: throw ValidationException(
            message = "$reason.",
            details = listOf(ErrorDetail(field = field, reason = reason)),
        )
}
