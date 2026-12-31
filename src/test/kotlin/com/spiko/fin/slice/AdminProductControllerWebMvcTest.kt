package com.spiko.fin.slice

import com.spiko.fin.product.adapter.`in`.web.AdminProductController
import com.spiko.fin.product.application.port.`in`.CreateProductCommand
import com.spiko.fin.product.application.port.`in`.CreateProductResult
import com.spiko.fin.product.application.port.`in`.ListProductsQuery
import com.spiko.fin.product.application.port.`in`.ListProductsUseCase
import com.spiko.fin.product.application.port.`in`.ManageProductUseCase
import com.spiko.fin.product.application.port.`in`.ProductPage
import com.spiko.fin.product.application.port.`in`.UpdateProductNavCommand
import com.spiko.fin.product.application.port.`in`.UpdateProductStatusCommand
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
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
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [AdminProductController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    AdminProductControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("AdminProductController WebMvc Slice Tests")
class AdminProductControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var listProductsUseCase: ListProductsUseCase

    @Autowired
    private lateinit var manageProductUseCase: ManageProductUseCase

    private val adminUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
    private val productUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-2f2e3a4b5c6d")
    private val fixedInstant = Instant.parse("2026-12-10T06:30:00Z")

    private val sampleProduct =
        InvestmentProduct(
            id = ProductId(productUuid),
            code = "BOND_US_10Y",
            name = "US 10Y Treasury Bond Fund",
            productType = ProductType.BOND,
            currency = "USD",
            currentNav = BigDecimal("100.50000000"),
            minInvestmentAmount = Money.of("250.0000", "USD"),
            feeBps = 15,
            status = ProductStatus.ACTIVE,
            version = 0L,
            updatedAt = fixedInstant,
        )

    private val validCreateBody =
        """
        {
          "code": "BOND_US_10Y",
          "name": "US 10Y Treasury Bond Fund",
          "productType": "BOND",
          "currency": "USD",
          "currentNav": 100.50,
          "minInvestmentAmount": 250.00,
          "feeBps": 15,
          "actorId": "99999999-9999-7000-8000-999999999999"
        }
        """.trimIndent()

    @BeforeEach
    fun resetMocks() {
        clearAllMocks()
    }

    @Test
    fun `unauthenticated requests receive 401 on all admin product endpoints`() {
        mockMvc.get("/api/v1/admin/products").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("UNAUTHORIZED") }
        }
        mockMvc
            .post("/api/v1/admin/products") {
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
        mockMvc
            .patch("/api/v1/admin/products/$productUuid/price") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"navPrice":101.25,"expectedVersion":0}"""
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
        mockMvc
            .patch("/api/v1/admin/products/$productUuid/status") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"status":"SUSPENDED","expectedVersion":0}"""
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
    }

    @Test
    fun `INVESTOR and AUDITOR receive 403 FORBIDDEN on all admin product endpoints`() {
        listOf("INVESTOR", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/admin/products") { with(roleJwt(adminUuid, role)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
            mockMvc
                .post("/api/v1/admin/products") {
                    with(roleJwt(adminUuid, role))
                    contentType = MediaType.APPLICATION_JSON
                    content = validCreateBody
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
            mockMvc
                .patch("/api/v1/admin/products/$productUuid/price") {
                    with(roleJwt(adminUuid, role))
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"navPrice":101.25,"expectedVersion":0}"""
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
            mockMvc
                .patch("/api/v1/admin/products/$productUuid/status") {
                    with(roleJwt(adminUuid, role))
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"status":"SUSPENDED","expectedVersion":0}"""
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }
    }

    @Test
    fun `GET admin products defaults status to null so suspended products are included`() {
        val suspended = sampleProduct.copy(status = ProductStatus.SUSPENDED)
        val querySlot = slot<ListProductsQuery>()
        every { listProductsUseCase.listProducts(capture(querySlot)) } returns
            ProductPage(listOf(sampleProduct, suspended), 0, 20, 2L, 1, false, false)

        mockMvc
            .get("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.items.length()") { value(2) }
                jsonPath("$.data.items[1].status") { value("SUSPENDED") }
                jsonPath("$.data.pagination.totalElements") { value(2) }
                jsonPath("$.meta.pagination.totalElements") { value(2) }
            }

        assertThat(querySlot.captured.status).isNull()
        assertThat(querySlot.captured.productType).isNull()
    }

    @Test
    fun `POST admin products creates without Idempotency-Key and binds actorId from JWT sub`() {
        val commandSlot = slot<CreateProductCommand>()
        every { manageProductUseCase.createProduct(capture(commandSlot)) } returns
            CreateProductResult(product = sampleProduct, replayed = false)

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isCreated() }
                header { doesNotExist(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED) }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.id") { value(productUuid.toString()) }
                jsonPath("$.data.code") { value("BOND_US_10Y") }
                jsonPath("$.data.currentNav") { value("100.50000000") }
                jsonPath("$.data.minInvestmentAmount") { value("250.0000") }
            }

        assertThat(commandSlot.captured.actorId).isEqualTo(UserId(adminUuid))
        assertThat(commandSlot.captured.idempotencyKey).isNull()
        assertThat(commandSlot.captured.currentNav).isEqualByComparingTo(BigDecimal("100.50"))
    }

    @Test
    fun `POST admin products supports Idempotency-Key creation and replay header`() {
        val commandSlot = slot<CreateProductCommand>()
        every { manageProductUseCase.createProduct(capture(commandSlot)) } returnsMany
            listOf(
                CreateProductResult(product = sampleProduct, replayed = false),
                CreateProductResult(product = sampleProduct, replayed = true),
            )

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "prod-key-001")
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isCreated() }
                header { doesNotExist(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED) }
            }

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "prod-key-001")
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isCreated() }
                header { string(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true") }
            }

        assertThat(commandSlot.captured.idempotencyKey).isEqualTo("prod-key-001")
    }

    @Test
    fun `POST admin products rejects blank or overlong Idempotency-Key with 400`() {
        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "   ")
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k".repeat(65))
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `POST admin products enforces DTO validation bounds with 400 VALIDATION_FAILED`() {
        val invalidBody =
            """
            {
              "code": "-bad",
              "name": "A",
              "productType": "BOND",
              "currency": "US",
              "currentNav": 0,
              "minInvestmentAmount": 10.12345,
              "feeBps": 10001
            }
            """.trimIndent()

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = invalidBody
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(6) }
            }

        val badScaleAndFee =
            """
            {
              "code": "${"A".repeat(65)}",
              "name": "${"N".repeat(256)}",
              "productType": "EQUITY",
              "currentNav": 1.123456789,
              "minInvestmentAmount": 0,
              "feeBps": -1
            }
            """.trimIndent()

        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = badScaleAndFee
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(5) }
            }
    }

    @Test
    fun `PATCH price and status succeed and bind actorId from JWT sub`() {
        val navSlot = slot<UpdateProductNavCommand>()
        val statusSlot = slot<UpdateProductStatusCommand>()
        every { manageProductUseCase.updateNavPrice(capture(navSlot)) } returns
            sampleProduct.copy(currentNav = BigDecimal("105.12345678"), version = 1L)
        every { manageProductUseCase.updateStatus(capture(statusSlot)) } returns
            sampleProduct.copy(status = ProductStatus.SUSPENDED, version = 2L)

        mockMvc
            .patch("/api/v1/admin/products/$productUuid/price") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"navPrice":105.12345678,"expectedVersion":0}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.currentNav") { value("105.12345678") }
                jsonPath("$.data.version") { value(1) }
            }

        mockMvc
            .patch("/api/v1/admin/products/$productUuid/status") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"status":"SUSPENDED","expectedVersion":1}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.status") { value("SUSPENDED") }
                jsonPath("$.data.version") { value(2) }
            }

        assertThat(navSlot.captured.actorId).isEqualTo(UserId(adminUuid))
        assertThat(navSlot.captured.productId).isEqualTo(ProductId(productUuid))
        assertThat(statusSlot.captured.actorId).isEqualTo(UserId(adminUuid))
        assertThat(statusSlot.captured.productId).isEqualTo(ProductId(productUuid))
    }

    @Test
    fun `PATCH price and status enforce DTO validation bounds with 400 VALIDATION_FAILED`() {
        mockMvc
            .patch("/api/v1/admin/products/$productUuid/price") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"navPrice":0,"expectedVersion":-1}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(2) }
            }

        mockMvc
            .patch("/api/v1/admin/products/$productUuid/status") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"expectedVersion":-1}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(2) }
            }
    }

    @Test
    fun `POST conflicts map to 409 and 422 ApiResponse envelopes`() {
        every { manageProductUseCase.createProduct(any()) } throws ResourceAlreadyExistsException()
        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("RESOURCE_ALREADY_EXISTS") }
            }

        every { manageProductUseCase.createProduct(any()) } throws IdempotencyKeyConflictException()
        mockMvc
            .post("/api/v1/admin/products") {
                with(roleJwt(adminUuid, "ADMIN"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "prod-conflict-key")
                contentType = MediaType.APPLICATION_JSON
                content = validCreateBody
            }.andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.error.code") { value("IDEMPOTENCY_KEY_CONFLICT") }
            }
    }

    @Test
    fun `PATCH conflicts map to 404 and 409 retryable ApiResponse envelopes`() {
        every { manageProductUseCase.updateNavPrice(any()) } throws ResourceNotFoundException()
        every { manageProductUseCase.updateStatus(any()) } throws ResourceNotFoundException()
        listOf(
            "/api/v1/admin/products/$productUuid/price" to """{"navPrice":101.00,"expectedVersion":0}""",
            "/api/v1/admin/products/$productUuid/status" to """{"status":"SUSPENDED","expectedVersion":0}""",
        ).forEach { (path, body) ->
            mockMvc
                .patch(path) {
                    with(roleJwt(adminUuid, "ADMIN"))
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }.andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
                }
        }

        every { manageProductUseCase.updateNavPrice(any()) } throws ConcurrentModificationException()
        every { manageProductUseCase.updateStatus(any()) } throws ConcurrentModificationException()
        listOf(
            "/api/v1/admin/products/$productUuid/price" to """{"navPrice":101.00,"expectedVersion":0}""",
            "/api/v1/admin/products/$productUuid/status" to """{"status":"SUSPENDED","expectedVersion":0}""",
        ).forEach { (path, body) ->
            mockMvc
                .patch(path) {
                    with(roleJwt(adminUuid, "ADMIN"))
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }.andExpect {
                    status { isConflict() }
                    jsonPath("$.error.code") { value("CONCURRENT_MODIFICATION") }
                    jsonPath("$.error.retryable") { value(true) }
                }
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
class AdminProductControllerSliceConfig {
    @Bean
    fun listProductsUseCase(): ListProductsUseCase = mockk()

    @Bean
    fun manageProductUseCase(): ManageProductUseCase = mockk()
}
