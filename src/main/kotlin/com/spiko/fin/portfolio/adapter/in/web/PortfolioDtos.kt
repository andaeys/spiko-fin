package com.spiko.fin.portfolio.adapter.`in`.web

import com.spiko.fin.portfolio.domain.AssetAllocation
import com.spiko.fin.portfolio.domain.HoldingValuation
import com.spiko.fin.portfolio.domain.PortfolioSummary
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class HoldingValuationResponse(
    val holdingId: UUID,
    val productId: UUID,
    val productCode: String,
    val productName: String,
    val productType: String,
    val currency: String,
    val units: BigDecimal,
    val avgCostBasis: BigDecimal,
    val totalCostBasis: BigDecimal,
    val currentNav: BigDecimal,
    val marketValue: BigDecimal,
    val unrealizedPnl: BigDecimal,
    val unrealizedPnlPct: BigDecimal,
    val realizedPnl: BigDecimal,
    val updatedAt: Instant,
) {
    companion object {
        fun from(valuation: HoldingValuation): HoldingValuationResponse =
            HoldingValuationResponse(
                holdingId = valuation.holdingId.value,
                productId = valuation.productId.value,
                productCode = valuation.productCode,
                productName = valuation.productName,
                productType = valuation.productType.name,
                currency = valuation.currency,
                units = valuation.units.units,
                avgCostBasis = valuation.avgCostBasis,
                totalCostBasis = valuation.totalCostBasis.amount,
                currentNav = valuation.currentNav,
                marketValue = valuation.marketValue.amount,
                unrealizedPnl = valuation.unrealizedPnl.amount,
                unrealizedPnlPct = valuation.unrealizedPnlPct,
                realizedPnl = valuation.realizedPnl.amount,
                updatedAt = valuation.updatedAt,
            )
    }
}

data class AssetAllocationResponse(
    val productType: String,
    val marketValue: BigDecimal,
    val allocationPct: BigDecimal,
) {
    companion object {
        fun from(allocation: AssetAllocation): AssetAllocationResponse =
            AssetAllocationResponse(
                productType = allocation.productType.name,
                marketValue = allocation.marketValue.amount,
                allocationPct = allocation.allocationPct,
            )
    }
}

data class PortfolioSummaryResponse(
    val userId: UUID,
    val currency: String,
    val cashBalance: BigDecimal,
    val totalCostBasis: BigDecimal,
    val totalMarketValue: BigDecimal,
    val totalNetWorth: BigDecimal,
    val totalUnrealizedPnl: BigDecimal,
    val totalUnrealizedPnlPct: BigDecimal,
    val totalRealizedPnl: BigDecimal,
    val holdings: List<HoldingValuationResponse>,
    val allocationByProductType: List<AssetAllocationResponse>,
    val valuedAt: Instant,
) {
    companion object {
        fun from(summary: PortfolioSummary): PortfolioSummaryResponse =
            PortfolioSummaryResponse(
                userId = summary.userId.value,
                currency = summary.currency,
                cashBalance = summary.cashBalance.amount,
                totalCostBasis = summary.totalCostBasis.amount,
                totalMarketValue = summary.totalMarketValue.amount,
                totalNetWorth = summary.totalNetWorth.amount,
                totalUnrealizedPnl = summary.totalUnrealizedPnl.amount,
                totalUnrealizedPnlPct = summary.totalUnrealizedPnlPct,
                totalRealizedPnl = summary.totalRealizedPnl.amount,
                holdings = summary.holdings.map(HoldingValuationResponse::from),
                allocationByProductType = summary.allocationByProductType.map(AssetAllocationResponse::from),
                valuedAt = summary.valuedAt,
            )
    }
}
