package com.spiko.fin.product.adapter.`in`.web

import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ListProductsUseCase
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ForbiddenException
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.PageResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * REST adapter exposing authenticated read-only access to the investment product catalog and NAV history.
 */
@RestController
@RequestMapping("/api/v1/products")
@Tag(name = "Products", description = "Investment product catalog and NAV price history")
class ProductController(
    private val listProductsUseCase: ListProductsUseCase,
    private val getProductUseCase: GetProductUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "List investment products with optional type, status, and pagination filters")
    fun listProducts(
        @RequestParam(required = false) productType: ProductType? = null,
        @RequestParam(defaultValue = "ACTIVE") status: ProductStatus = ProductStatus.ACTIVE,
        @RequestParam(defaultValue = "0") page: Int = ListProductsQuery.DEFAULT_PAGE,
        @RequestParam(defaultValue = "20") size: Int = ListProductsQuery.DEFAULT_SIZE,
        authentication: Authentication? = null,
    ): ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> {
        if (status != ProductStatus.ACTIVE && !isAdmin(authentication)) {
            throw ForbiddenException("Only administrators may filter products by status '$status'.")
        }
        return listProductsUseCase
            .listProducts(
                ListProductsQuery(
                    productType = productType,
                    status = status,
                    page = page,
                    size = size,
                ),
            ).toPageResponse(responseWriter)
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Retrieve an investment product by identifier")
    fun getProduct(
        @PathVariable id: UUID,
        authentication: Authentication? = null,
    ): ResponseEntity<ApiResponse<ProductResponse>> {
        val product = getProductUseCase.getProduct(ProductId(id))
        requireVisibleToCaller(product.status, authentication)
        return ResponseEntity.ok(
            ApiResponse.ok(ProductResponse.from(product), responseWriter.buildMeta()),
        )
    }

    @GetMapping("/{id}/prices")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Retrieve paginated append-only NAV price history for a product")
    fun getPriceHistory(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "0") page: Int = GetPriceHistoryQuery.DEFAULT_PAGE,
        @RequestParam(defaultValue = "20") size: Int = GetPriceHistoryQuery.DEFAULT_SIZE,
        authentication: Authentication? = null,
    ): ResponseEntity<ApiResponse<PageResponse<ProductPricePointResponse>>> {
        val productId = ProductId(id)
        if (!isAdmin(authentication)) {
            val product = getProductUseCase.getProduct(productId)
            requireVisibleToCaller(product.status, authentication)
        }
        return getProductUseCase
            .getPriceHistory(
                GetPriceHistoryQuery(
                    productId = productId,
                    page = page,
                    size = size,
                ),
            ).toPageResponse(responseWriter)
    }

    private fun isAdmin(authentication: Authentication?): Boolean =
        authentication?.authorities?.any { it.authority == ROLE_ADMIN_AUTHORITY } == true

    private fun requireVisibleToCaller(
        status: ProductStatus,
        authentication: Authentication?,
    ) {
        if (status != ProductStatus.ACTIVE && !isAdmin(authentication)) {
            throw ForbiddenException("Only administrators may access products with status '$status'.")
        }
    }

    companion object {
        private const val ROLE_ADMIN_AUTHORITY = "ROLE_ADMIN"
    }
}
