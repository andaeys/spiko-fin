package com.spiko.fin.slice

import com.spiko.fin.portfolio.adapter.`in`.web.PortfolioController
import com.spiko.fin.portfolio.application.port.`in`.GetPortfolioUseCase
import com.spiko.fin.portfolio.domain.AssetAllocation
import com.spiko.fin.portfolio.domain.HoldingValuation
import com.spiko.fin.portfolio.domain.PortfolioSummary
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.HoldingId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [PortfolioController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    PortfolioControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("PortfolioController WebMvc Slice Tests")
class PortfolioControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var getPortfolioUseCase: GetPortfolioUseCase

    private val investorUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
    private val holdingUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-4f2e3a4b5c6d")
    private val productUuid = UUID.fromString("00000000-0000-7000-8000-000000000101")
    private val fixedInstant = Instant.parse("2027-01-01T02:00:00Z")

    private val sampleValuation =
        HoldingValuation(
            holdingId = HoldingId(holdingUuid),
            productId = ProductId(productUuid),
            productCode = "SPIKO-MMF-USD",
            productName = "Spiko USD Money Market Fund",
            productType = ProductType.MONEY_MARKET,
            currency = "USD",
            units = Quantity.of("5.00000000"),
            avgCostBasis = BigDecimal("100.10000000"),
            totalCostBasis = Money.of("500.5000", "USD"),
            currentNav = BigDecimal("120.00000000"),
            marketValue = Money.of("600.0000", "USD"),
            unrealizedPnl = Money.of("99.5000", "USD"),
            unrealizedPnlPct = BigDecimal("19.8801"),
            realizedPnl = Money.of("25.0000", "USD"),
            updatedAt = fixedInstant,
        )

    @BeforeEach
    fun resetMocks() {
        clearAllMocks()
    }

    @Test
    fun `unauthenticated receives 401 and ADMIN or AUDITOR receive 403`() {
        mockMvc.get("/api/v1/portfolio").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("UNAUTHORIZED") }
        }
        mockMvc.get("/api/v1/portfolio/holdings/$productUuid").andExpect {
            status { isUnauthorized() }
        }

        listOf("ADMIN", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/portfolio") { with(roleJwt(investorUuid, role)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }
    }

    @Test
    fun `GET portfolio returns full mark-to-market summary with plain-string BigDecimals`() {
        every { getPortfolioUseCase.getPortfolio(UserId(investorUuid), "USD") } returns
            PortfolioSummary(
                userId = UserId(investorUuid),
                currency = "USD",
                cashBalance = Money.of("400.0000", "USD"),
                totalCostBasis = Money.of("500.5000", "USD"),
                totalMarketValue = Money.of("600.0000", "USD"),
                totalNetWorth = Money.of("1000.0000", "USD"),
                totalUnrealizedPnl = Money.of("99.5000", "USD"),
                totalUnrealizedPnlPct = BigDecimal("19.8801"),
                totalRealizedPnl = Money.of("25.0000", "USD"),
                holdings = listOf(sampleValuation),
                allocationByProductType =
                    listOf(
                        AssetAllocation(
                            productType = ProductType.MONEY_MARKET,
                            marketValue = Money.of("600.0000", "USD"),
                            allocationPct = BigDecimal("100.0000"),
                        ),
                    ),
                valuedAt = fixedInstant,
            )

        mockMvc
            .get("/api/v1/portfolio") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.currency") { value("USD") }
                jsonPath("$.data.cashBalance") { value("400.0000") }
                jsonPath("$.data.totalMarketValue") { value("600.0000") }
                jsonPath("$.data.totalNetWorth") { value("1000.0000") }
                jsonPath("$.data.totalUnrealizedPnl") { value("99.5000") }
                jsonPath("$.data.totalRealizedPnl") { value("25.0000") }
                jsonPath("$.data.holdings[0].productCode") { value("SPIKO-MMF-USD") }
                jsonPath("$.data.holdings[0].units") { value("5.00000000") }
                jsonPath("$.data.allocationByProductType[0].allocationPct") { value("100.0000") }
            }
    }

    @Test
    fun `GET holding returns valuation, 404 when missing, and 400 on invalid UUID`() {
        every { getPortfolioUseCase.getHolding(UserId(investorUuid), ProductId(productUuid)) } returns sampleValuation

        mockMvc
            .get("/api/v1/portfolio/holdings/$productUuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.avgCostBasis") { value("100.10000000") }
                jsonPath("$.data.marketValue") { value("600.0000") }
                jsonPath("$.data.realizedPnl") { value("25.0000") }
            }

        every { getPortfolioUseCase.getHolding(UserId(investorUuid), ProductId(productUuid)) } throws
            ResourceNotFoundException()
        mockMvc
            .get("/api/v1/portfolio/holdings/$productUuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
            }

        mockMvc
            .get("/api/v1/portfolio/holdings/invalid-uuid") { with(roleJwt(investorUuid, "INVESTOR")) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }
    }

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
class PortfolioControllerSliceConfig {
    @Bean
    fun getPortfolioUseCase(): GetPortfolioUseCase = mockk()
}
