package com.spiko.fin.slice

import com.spiko.fin.product.adapter.`in`.web.ProductController
import com.spiko.fin.product.application.port.`in`.GetPriceHistoryQuery
import com.spiko.fin.product.application.port.`in`.GetProductUseCase
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ListProductsUseCase
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.ProductPricePage
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductPricePoint
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ResourceNotFoundException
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
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [ProductController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    ProductControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("ProductController WebMvc Slice Tests")
class ProductControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var listProductsUseCase: ListProductsUseCase

    @Autowired
    private lateinit var getProductUseCase: GetProductUseCase

    private val userUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
    private val productUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-2f2e3a4b5c6d")
    private val pricePointUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-3f2e3a4b5c6d")
    private val fixedInstant = Instant.parse("2026-12-10T06:30:00Z")

    private val sampleProduct =
        InvestmentProduct(
            id = ProductId(productUuid),
            code = "MMF_USD_01",
            name = "USD Treasury Money Market Fund",
            productType = ProductType.MONEY_MARKET,
            currency = "USD",
            currentNav = BigDecimal("102.34567890"),
            minInvestmentAmount = Money.of("100.0000", "USD"),
            feeBps = 25,
            status = ProductStatus.ACTIVE,
            version = 2L,
            updatedAt = fixedInstant,
        )

    private val samplePricePoint =
        ProductPricePoint(
            id = pricePointUuid,
            productId = ProductId(productUuid),
            navPrice = BigDecimal("102.34567890"),
            effectiveAt = fixedInstant,
        )

    @BeforeEach
    fun resetMocks() {
        clearAllMocks()
    }

    @Test
    fun `unauthenticated requests receive 401 on all product endpoints`() {
        listOf(
            "/api/v1/products",
            "/api/v1/products/$productUuid",
            "/api/v1/products/$productUuid/prices",
        ).forEach { path ->
            mockMvc.get(path).andExpect {
                status { isUnauthorized() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
        }
    }

    @Test
    fun `INVESTOR, ADMIN, and AUDITOR receive 200 OK on all product read endpoints`() {
        every { listProductsUseCase.listProducts(any()) } returns
            ProductPage(listOf(sampleProduct), 0, 20, 1L, 1, false, false)
        every { getProductUseCase.getProduct(ProductId(productUuid)) } returns sampleProduct
        every { getProductUseCase.getPriceHistory(any()) } returns
            ProductPricePage(listOf(samplePricePoint), 0, 20, 1L, 1, false, false)

        listOf("INVESTOR", "ADMIN", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/products") { with(roleJwt(userUuid, role)) }
                .andExpect { status { isOk() } }

            mockMvc
                .get("/api/v1/products/$productUuid") { with(roleJwt(userUuid, role)) }
                .andExpect { status { isOk() } }

            mockMvc
                .get("/api/v1/products/$productUuid/prices") { with(roleJwt(userUuid, role)) }
                .andExpect { status { isOk() } }
        }
    }

    @Test
    fun `GET products defaults status to ACTIVE and populates pagination in data and meta`() {
        val querySlot = slot<ListProductsQuery>()
        every { listProductsUseCase.listProducts(capture(querySlot)) } returns
            ProductPage(
                items = listOf(sampleProduct),
                page = 1,
                size = 10,
                totalElements = 25L,
                totalPages = 3,
                hasNext = true,
                hasPrevious = true,
            )

        mockMvc
            .get("/api/v1/products?productType=MONEY_MARKET&page=1&size=10") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.items[0].id") { value(productUuid.toString()) }
                jsonPath("$.data.items[0].code") { value("MMF_USD_01") }
                jsonPath("$.data.items[0].currentNav") { value("102.34567890") }
                jsonPath("$.data.items[0].minInvestmentAmount") { value("100.0000") }
                jsonPath("$.data.pagination.page") { value(1) }
                jsonPath("$.data.pagination.size") { value(10) }
                jsonPath("$.data.pagination.totalElements") { value(25) }
                jsonPath("$.data.pagination.totalPages") { value(3) }
                jsonPath("$.data.pagination.hasNext") { value(true) }
                jsonPath("$.data.pagination.hasPrevious") { value(true) }
                jsonPath("$.meta.pagination.page") { value(1) }
                jsonPath("$.meta.pagination.size") { value(10) }
                jsonPath("$.meta.pagination.totalElements") { value(25) }
                jsonPath("$.meta.pagination.totalPages") { value(3) }
                jsonPath("$.meta.pagination.hasNext") { value(true) }
                jsonPath("$.meta.pagination.hasPrevious") { value(true) }
            }

        assertThat(querySlot.captured.productType).isEqualTo(ProductType.MONEY_MARKET)
        assertThat(querySlot.captured.status).isEqualTo(ProductStatus.ACTIVE)
        assertThat(querySlot.captured.page).isEqualTo(1)
        assertThat(querySlot.captured.size).isEqualTo(10)
    }

    @Test
    fun `GET products forwards explicit status filter`() {
        val querySlot = slot<ListProductsQuery>()
        every { listProductsUseCase.listProducts(capture(querySlot)) } returns
            ProductPage(emptyList(), 0, 20, 0L, 0, false, false)

        mockMvc
            .get("/api/v1/products?status=SUSPENDED") {
                with(roleJwt(userUuid, "ADMIN"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.items.length()") { value(0) }
            }

        assertThat(querySlot.captured.status).isEqualTo(ProductStatus.SUSPENDED)
    }

    @Test
    fun `GET products rejects non-ACTIVE status filter for non-admin callers with 403`() {
        mockMvc
            .get("/api/v1/products?status=SUSPENDED") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("FORBIDDEN") }
            }
    }

    @Test
    fun `GET product detail and price history deny SUSPENDED product to non-admins and allow ADMIN`() {
        val suspendedProduct = sampleProduct.copy(status = ProductStatus.SUSPENDED)
        every { getProductUseCase.getProduct(ProductId(productUuid)) } returns suspendedProduct
        every { getProductUseCase.getPriceHistory(any()) } returns
            ProductPricePage(listOf(samplePricePoint), 0, 20, 1L, 1, false, false)

        listOf("INVESTOR", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/products/$productUuid") { with(roleJwt(userUuid, role)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }

            mockMvc
                .get("/api/v1/products/$productUuid/prices") { with(roleJwt(userUuid, role)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }

        mockMvc
            .get("/api/v1/products/$productUuid") { with(roleJwt(userUuid, "ADMIN")) }
            .andExpect { status { isOk() } }

        mockMvc
            .get("/api/v1/products/$productUuid/prices") { with(roleJwt(userUuid, "ADMIN")) }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `GET product detail and price history serialize BigDecimal values as plain strings`() {
        val historySlot = slot<GetPriceHistoryQuery>()
        every { getProductUseCase.getProduct(ProductId(productUuid)) } returns sampleProduct
        every { getProductUseCase.getPriceHistory(capture(historySlot)) } returns
            ProductPricePage(listOf(samplePricePoint), 0, 5, 1L, 1, false, false)

        mockMvc
            .get("/api/v1/products/$productUuid") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.id") { value(productUuid.toString()) }
                jsonPath("$.data.productType") { value("MONEY_MARKET") }
                jsonPath("$.data.currency") { value("USD") }
                jsonPath("$.data.currentNav") { value("102.34567890") }
                jsonPath("$.data.minInvestmentAmount") { value("100.0000") }
                jsonPath("$.data.feeBps") { value(25) }
                jsonPath("$.data.status") { value("ACTIVE") }
                jsonPath("$.data.version") { value(2) }
            }

        mockMvc
            .get("/api/v1/products/$productUuid/prices?page=0&size=5") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.items[0].id") { value(pricePointUuid.toString()) }
                jsonPath("$.data.items[0].productId") { value(productUuid.toString()) }
                jsonPath("$.data.items[0].navPrice") { value("102.34567890") }
                jsonPath("$.data.pagination.size") { value(5) }
                jsonPath("$.meta.pagination.size") { value(5) }
            }

        assertThat(historySlot.captured.productId).isEqualTo(ProductId(productUuid))
        assertThat(historySlot.captured.page).isEqualTo(0)
        assertThat(historySlot.captured.size).isEqualTo(5)
    }

    @Test
    fun `invalid UUID or invalid productType enum returns 400 INVALID_PARAMETER`() {
        mockMvc
            .get("/api/v1/products/not-a-uuid") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }

        mockMvc
            .get("/api/v1/products/not-a-uuid/prices") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }

        mockMvc
            .get("/api/v1/products?productType=CRYPTO") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }
    }

    @Test
    fun `missing product returns 404 RESOURCE_NOT_FOUND`() {
        every { getProductUseCase.getProduct(ProductId(productUuid)) } throws ResourceNotFoundException()
        every { getProductUseCase.getPriceHistory(any()) } throws ResourceNotFoundException()

        mockMvc
            .get("/api/v1/products/$productUuid") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
            }

        mockMvc
            .get("/api/v1/products/$productUuid/prices") {
                with(roleJwt(userUuid, "INVESTOR"))
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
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
class ProductControllerSliceConfig {
    @Bean
    fun listProductsUseCase(): ListProductsUseCase = mockk()

    @Bean
    fun getProductUseCase(): GetProductUseCase = mockk()
}
