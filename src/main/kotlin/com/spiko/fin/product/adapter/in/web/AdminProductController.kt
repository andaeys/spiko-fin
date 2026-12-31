package com.spiko.fin.product.adapter.`in`.web

import com.spiko.fin.product.application.port.`in`.CreateProductCommand
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ListProductsUseCase
import com.spiko.fin.product.application.port.`in`.ManageProductUseCase
import com.spiko.fin.product.application.port.`in`.UpdateProductNavCommand
import com.spiko.fin.product.application.port.`in`.UpdateProductStatusCommand
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import com.spiko.fin.shared.web.PageResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * REST adapter exposing administrative investment product catalog management endpoints.
 */
@RestController
@RequestMapping("/api/v1/admin/products")
@Tag(name = "Admin Products", description = "Administrative investment product catalog management")
class AdminProductController(
    private val listProductsUseCase: ListProductsUseCase,
    private val manageProductUseCase: ManageProductUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "List all investment products including suspended offerings")
    fun listProducts(
        @RequestParam(required = false) productType: ProductType? = null,
        @RequestParam(required = false) status: ProductStatus? = null,
        @RequestParam(defaultValue = "0") page: Int = ListProductsQuery.DEFAULT_PAGE,
        @RequestParam(defaultValue = "20") size: Int = ListProductsQuery.DEFAULT_SIZE,
    ): ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> =
        listProductsUseCase
            .listProducts(
                ListProductsQuery(
                    productType = productType,
                    status = status,
                    page = page,
                    size = size,
                ),
            ).toPageResponse(responseWriter)

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Create a new investment product and its initial NAV price snapshot")
    fun createProduct(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestHeader(value = IdempotencyService.HEADER_IDEMPOTENCY_KEY, required = false)
        idempotencyKey: String? = null,
        @Valid @RequestBody request: CreateProductRequest,
    ): ResponseEntity<ApiResponse<ProductResponse>> {
        val validatedKey = idempotencyKey?.let(IdempotencyService::validateKey)
        val result =
            manageProductUseCase.createProduct(
                CreateProductCommand(
                    actorId = currentUser.userId,
                    code = requireField(request.code, "code", "Code is required"),
                    name = requireField(request.name, "name", "Name is required"),
                    productType = requireField(request.productType, "productType", "Product type is required"),
                    currency = request.currency,
                    currentNav = requireField(request.currentNav, "currentNav", "Current NAV is required"),
                    minInvestmentAmount =
                        requireField(
                            request.minInvestmentAmount,
                            "minInvestmentAmount",
                            "Minimum investment amount is required",
                        ),
                    feeBps = requireField(request.feeBps, "feeBps", "Fee basis points is required"),
                    idempotencyKey = validatedKey,
                ),
            )
        val builder = ResponseEntity.status(HttpStatus.CREATED)
        if (result.replayed) {
            builder.header(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true")
        }
        return builder.body(
            ApiResponse.ok(ProductResponse.from(result.product), responseWriter.buildMeta()),
        )
    }

    @PatchMapping("/{id}/price")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update a product's NAV price with optimistic locking")
    fun updatePrice(
        @CurrentUser currentUser: AuthenticatedUser,
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateProductNavRequest,
    ): ResponseEntity<ApiResponse<ProductResponse>> {
        val updated =
            manageProductUseCase.updateNavPrice(
                UpdateProductNavCommand(
                    actorId = currentUser.userId,
                    productId = ProductId(id),
                    navPrice = requireField(request.navPrice, "navPrice", "NAV price is required"),
                    expectedVersion =
                        requireField(request.expectedVersion, "expectedVersion", "Expected version is required"),
                ),
            )
        return ResponseEntity.ok(
            ApiResponse.ok(ProductResponse.from(updated), responseWriter.buildMeta()),
        )
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Transition a product's lifecycle status with optimistic locking")
    fun updateStatus(
        @CurrentUser currentUser: AuthenticatedUser,
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateProductStatusRequest,
    ): ResponseEntity<ApiResponse<ProductResponse>> {
        val updated =
            manageProductUseCase.updateStatus(
                UpdateProductStatusCommand(
                    actorId = currentUser.userId,
                    productId = ProductId(id),
                    status = requireField(request.status, "status", "Status is required"),
                    expectedVersion =
                        requireField(request.expectedVersion, "expectedVersion", "Expected version is required"),
                ),
            )
        return ResponseEntity.ok(
            ApiResponse.ok(ProductResponse.from(updated), responseWriter.buildMeta()),
        )
    }
}
