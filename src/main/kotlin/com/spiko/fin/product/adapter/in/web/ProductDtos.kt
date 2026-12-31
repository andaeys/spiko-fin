package com.spiko.fin.product.adapter.`in`.web

import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.PageResponse
import com.spiko.fin.shared.web.PaginationMeta
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.http.ResponseEntity
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class CreateProductRequest(
    @field:NotBlank(message = "Code is required")
    @field:Size(
        min = InvestmentProduct.MIN_CODE_LENGTH,
        max = InvestmentProduct.MAX_CODE_LENGTH,
        message = "Code must be between 2 and 64 characters",
    )
    @field:Pattern(
        regexp = "^[A-Za-z0-9][A-Za-z0-9_-]*$",
        message = "Code must start with an alphanumeric character and contain only letters, digits, '_' or '-'",
    )
    val code: String? = null,
    @field:NotBlank(message = "Name is required")
    @field:Size(
        min = InvestmentProduct.MIN_NAME_LENGTH,
        max = InvestmentProduct.MAX_NAME_LENGTH,
        message = "Name must be between 2 and 255 characters",
    )
    val name: String? = null,
    @field:NotNull(message = "Product type is required")
    val productType: ProductType? = null,
    @field:Pattern(regexp = "^[A-Za-z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
    val currency: String = Money.DEFAULT_CURRENCY,
    @field:NotNull(message = "Current NAV is required")
    @field:DecimalMin(value = MIN_NAV_PRICE, inclusive = true, message = "Current NAV must be at least 0.00000001")
    @field:Digits(
        integer = MAX_NAV_INTEGER_DIGITS,
        fraction = MAX_NAV_FRACTION_DIGITS,
        message = "Current NAV must have at most 11 integer digits and 8 fractional digits",
    )
    val currentNav: BigDecimal? = null,
    @field:NotNull(message = "Minimum investment amount is required")
    @field:DecimalMin(
        value = MIN_INVESTMENT_AMOUNT,
        inclusive = true,
        message = "Minimum investment amount must be at least 0.0001",
    )
    @field:Digits(
        integer = MAX_AMOUNT_INTEGER_DIGITS,
        fraction = MAX_AMOUNT_FRACTION_DIGITS,
        message = "Minimum investment amount must have at most 15 integer digits and 4 fractional digits",
    )
    val minInvestmentAmount: BigDecimal? = null,
    @field:NotNull(message = "Fee basis points is required")
    @field:Min(value = MIN_FEE_BPS, message = "Fee basis points must be at least 0")
    @field:Max(value = MAX_FEE_BPS, message = "Fee basis points must not exceed 10000")
    val feeBps: Int? = null,
)

data class UpdateProductNavRequest(
    @field:NotNull(message = "NAV price is required")
    @field:DecimalMin(value = MIN_NAV_PRICE, inclusive = true, message = "NAV price must be at least 0.00000001")
    @field:Digits(
        integer = MAX_NAV_INTEGER_DIGITS,
        fraction = MAX_NAV_FRACTION_DIGITS,
        message = "NAV price must have at most 11 integer digits and 8 fractional digits",
    )
    val navPrice: BigDecimal? = null,
    @field:NotNull(message = "Expected version is required")
    @field:Min(value = MIN_VERSION, message = "Expected version must be non-negative")
    val expectedVersion: Long? = null,
)

data class UpdateProductStatusRequest(
    @field:NotNull(message = "Status is required")
    val status: ProductStatus? = null,
    @field:NotNull(message = "Expected version is required")
    @field:Min(value = MIN_VERSION, message = "Expected version must be non-negative")
    val expectedVersion: Long? = null,
)

data class ProductResponse(
    val id: UUID,
    val code: String,
    val name: String,
    val productType: String,
    val currency: String,
    val currentNav: BigDecimal,
    val minInvestmentAmount: BigDecimal,
    val feeBps: Int,
    val status: String,
    val version: Long,
    val updatedAt: Instant,
) {
    companion object {
        fun from(product: InvestmentProduct): ProductResponse =
            ProductResponse(
                id = product.id.value,
                code = product.code,
                name = product.name,
                productType = product.productType.name,
                currency = product.currency,
                currentNav = product.currentNav,
                minInvestmentAmount = product.minInvestmentAmount.amount,
                feeBps = product.feeBps,
                status = product.status.name,
                version = product.version,
                updatedAt = product.updatedAt,
            )
    }
}

data class ProductPricePointResponse(
    val id: UUID,
    val productId: UUID,
    val navPrice: BigDecimal,
    val effectiveAt: Instant,
) {
    companion object {
        fun from(point: ProductPricePoint): ProductPricePointResponse =
            ProductPricePointResponse(
                id = point.id,
                productId = point.productId.value,
                navPrice = point.navPrice,
                effectiveAt = point.effectiveAt,
            )
    }
}

internal fun ProductPage.toPageResponse(
    responseWriter: ApiErrorResponseWriter,
): ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> =
    buildPageResponse(
        items = items.map(ProductResponse::from),
        paginationMeta =
            buildPaginationMeta(
                page = page,
                size = size,
                totalElements = totalElements,
                totalPages = totalPages,
            ),
        responseWriter = responseWriter,
    )

internal fun ProductPricePage.toPageResponse(
    responseWriter: ApiErrorResponseWriter,
): ResponseEntity<ApiResponse<PageResponse<ProductPricePointResponse>>> =
    buildPageResponse(
        items = items.map(ProductPricePointResponse::from),
        paginationMeta =
            buildPaginationMeta(
                page = page,
                size = size,
                totalElements = totalElements,
                totalPages = totalPages,
            ),
        responseWriter = responseWriter,
    )

private fun <T> buildPageResponse(
    items: List<T>,
    paginationMeta: PaginationMeta,
    responseWriter: ApiErrorResponseWriter,
): ResponseEntity<ApiResponse<PageResponse<T>>> =
    ResponseEntity.ok(
        ApiResponse.ok(
            data = PageResponse(items = items, pagination = paginationMeta),
            meta = responseWriter.buildMeta(pagination = paginationMeta),
        ),
    )

private fun buildPaginationMeta(
    page: Int,
    size: Int,
    totalElements: Long,
    totalPages: Int,
): PaginationMeta =
    PaginationMeta(
        page = page,
        size = size,
        totalElements = totalElements,
        totalPages = totalPages,
        hasNext = page + 1 < totalPages,
        hasPrevious = page > 0,
    )

internal fun <T : Any> requireField(
    value: T?,
    field: String,
    reason: String,
): T =
    value ?: throw ValidationException(
        message = "$reason.",
        details = listOf(ErrorDetail(field = field, reason = reason)),
    )

private const val MIN_NAV_PRICE = "0.00000001"
private const val MIN_INVESTMENT_AMOUNT = "0.0001"
private const val MAX_NAV_INTEGER_DIGITS = 11
private const val MAX_NAV_FRACTION_DIGITS = 8
private const val MAX_AMOUNT_INTEGER_DIGITS = 15
private const val MAX_AMOUNT_FRACTION_DIGITS = 4
private const val MIN_FEE_BPS = 0L
private const val MAX_FEE_BPS = 10_000L
private const val MIN_VERSION = 0L
