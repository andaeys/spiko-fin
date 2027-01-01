package com.spiko.fin.portfolio.adapter.`in`.web

import com.spiko.fin.portfolio.application.port.`in`.GetPortfolioUseCase
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * REST adapter exposing authenticated investor mark-to-market portfolio analytics and holdings.
 */
@RestController
@RequestMapping("/api/v1/portfolio")
@Tag(name = "Portfolio", description = "Investor portfolio valuation, P&L analytics, and asset allocation")
class PortfolioController(
    private val getPortfolioUseCase: GetPortfolioUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Retrieve full mark-to-market portfolio summary for the authenticated investor")
    fun getPortfolio(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestParam(defaultValue = Money.DEFAULT_CURRENCY) currency: String,
    ): ResponseEntity<ApiResponse<PortfolioSummaryResponse>> {
        val summary = getPortfolioUseCase.getPortfolio(currentUser.userId, currency)
        return ResponseEntity.ok(
            ApiResponse.ok(PortfolioSummaryResponse.from(summary), responseWriter.buildMeta()),
        )
    }

    @GetMapping("/holdings/{productId}")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Retrieve holding valuation and lifetime realized P&L for a specific product")
    fun getHolding(
        @CurrentUser currentUser: AuthenticatedUser,
        @PathVariable productId: UUID,
    ): ResponseEntity<ApiResponse<HoldingValuationResponse>> {
        val valuation = getPortfolioUseCase.getHolding(currentUser.userId, ProductId(productId))
        return ResponseEntity.ok(
            ApiResponse.ok(HoldingValuationResponse.from(valuation), responseWriter.buildMeta()),
        )
    }
}
