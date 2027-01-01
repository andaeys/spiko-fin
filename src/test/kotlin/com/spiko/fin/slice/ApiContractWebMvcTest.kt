package com.spiko.fin.slice

import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.PageResponse
import com.spiko.fin.shared.web.RateLimitDecision
import com.spiko.fin.shared.web.RateLimitingFilter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

@WebMvcTest(controllers = [ApiContractTestController::class])
@Import(SpikoWebMvcSliceSupportConfig::class)
@ActiveProfiles("test")
@DisplayName("API Contract & Security Filter Chain WebMvc Slice Tests")
class ApiContractWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var stubRateLimiter: MutableStubRateLimiter

    @BeforeEach
    fun resetRateLimiter() {
        stubRateLimiter.nextDecision =
            RateLimitDecision(allowed = true, limit = 120L, remaining = 119L, retryAfterSeconds = 0L)
        stubRateLimiter.lastBucket = null
        stubRateLimiter.lastClientKey = null
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `returns standard ApiResponse envelope with plain-string BigDecimal and X-Request-Id header`() {
        mockMvc
            .get("/api/v1/test-contract/order") {
                header(CorrelationIdFilter.HEADER_REQUEST_ID, "req-contract-001")
            }.andExpect {
                status { isOk() }
                header { string(CorrelationIdFilter.HEADER_REQUEST_ID, "req-contract-001") }
                header { string(RateLimitingFilter.HEADER_LIMIT, "120") }
                header { string(RateLimitingFilter.HEADER_REMAINING, "119") }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.grossAmount") { value("500.0000") }
                jsonPath("$.data.units") { value("4.98753117") }
                jsonPath("$.error") { isEmpty() }
                jsonPath("$.meta.requestId") { value("req-contract-001") }
                jsonPath("$.meta.timestamp") { isNotEmpty() }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `returns PageResponse with normalized pagination metadata`() {
        mockMvc
            .get("/api/v1/test-contract/page")
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.items[0]") { value("SPIKO-MMF-USD") }
                jsonPath("$.data.pagination.page") { value(0) }
                jsonPath("$.data.pagination.totalElements") { value(3) }
                jsonPath("$.data.pagination.hasNext") { value(true) }
                jsonPath("$.meta.pagination.totalPages") { value(3) }
            }
    }

    @Test
    fun `filter chain returns unified 401 ApiResponse JSON when unauthenticated`() {
        mockMvc
            .get("/api/v1/test-contract/order")
            .andExpect {
                status { isUnauthorized() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.data") { isEmpty() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
                jsonPath("$.error.retryable") { value(false) }
                jsonPath("$.meta.requestId") { isNotEmpty() }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `method security denies non-admin access with unified 403 ApiResponse JSON`() {
        mockMvc
            .get("/api/v1/test-contract/admin-only")
            .andExpect {
                status { isForbidden() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("FORBIDDEN") }
                jsonPath("$.error.retryable") { value(false) }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `rate limiter filter returns unified 429 ApiResponse JSON and Retry-After header when exhausted`() {
        stubRateLimiter.nextDecision =
            RateLimitDecision(allowed = false, limit = 20L, remaining = 0L, retryAfterSeconds = 37L)

        mockMvc
            .get("/api/v1/auth/test-check")
            .andExpect {
                status { isTooManyRequests() }
                header { string(RateLimitingFilter.HEADER_RETRY_AFTER, "37") }
                header { string(RateLimitingFilter.HEADER_LIMIT, "20") }
                header { string(RateLimitingFilter.HEADER_REMAINING, "0") }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("RATE_LIMIT_EXCEEDED") }
                jsonPath("$.error.retryable") { value(true) }
            }
    }

    @Test
    @WithMockUser(username = "019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d", roles = ["INVESTOR"])
    fun `rate limiter executes after authentication and restricts actuator info and metrics to admin`() {
        mockMvc
            .get("/api/v1/test-contract/order")
            .andExpect { status { isOk() } }

        assertThat(stubRateLimiter.lastBucket).isEqualTo("default")
        assertThat(stubRateLimiter.lastClientKey).isEqualTo("user:019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")

        listOf("/actuator/info", "/actuator/metrics", "/actuator/metrics/jvm.memory.used").forEach { path ->
            mockMvc
                .get(path)
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }
    }

    @Test
    @WithMockUser(username = "admin-user", roles = ["ADMIN"])
    fun `admin role passes security check for actuator info and metrics endpoints`() {
        listOf("/actuator/info", "/actuator/metrics").forEach { path ->
            mockMvc
                .get(path)
                .andExpect {
                    status { isNotFound() }
                }
        }
    }
}

@RestController
@RequestMapping("/api/v1/test-contract")
class ApiContractTestController(
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping("/order")
    fun sampleOrder(): ApiResponse<SampleFinancialPayload> =
        ApiResponse.ok(
            data =
                SampleFinancialPayload(
                    grossAmount = BigDecimal("500.0000"),
                    units = BigDecimal("4.98753117"),
                ),
            meta = responseWriter.buildMeta(),
        )

    @GetMapping("/page")
    fun samplePage(): ApiResponse<PageResponse<String>> {
        val page = PageImpl(listOf("SPIKO-MMF-USD"), PageRequest.of(0, 1), 3L)
        val payload = PageResponse.from(page)
        return ApiResponse.ok(
            data = payload,
            meta = responseWriter.buildMeta(pagination = payload.pagination),
        )
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin-only")
    fun adminOnly(): ApiResponse<String> = ApiResponse.ok("ok", responseWriter.buildMeta())
}

data class SampleFinancialPayload(
    val grossAmount: BigDecimal,
    val units: BigDecimal,
)
