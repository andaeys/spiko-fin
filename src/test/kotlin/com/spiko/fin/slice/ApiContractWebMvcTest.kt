package com.spiko.fin.slice

import com.spiko.fin.shared.config.JacksonConfig
import com.spiko.fin.shared.config.ObservabilityConfig
import com.spiko.fin.shared.config.RateLimitProperties
import com.spiko.fin.shared.config.SecurityConfig
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.GlobalExceptionHandler
import com.spiko.fin.shared.web.PageResponse
import com.spiko.fin.shared.web.RateLimitDecision
import com.spiko.fin.shared.web.RateLimiter
import com.spiko.fin.shared.web.RateLimitingFilter
import com.spiko.fin.shared.web.RestAccessDeniedHandler
import com.spiko.fin.shared.web.RestAuthenticationEntryPoint
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

@WebMvcTest(controllers = [ApiContractTestController::class])
@Import(
    SecurityConfig::class,
    JacksonConfig::class,
    ObservabilityConfig::class,
    GlobalExceptionHandler::class,
    ApiErrorResponseWriter::class,
    RestAuthenticationEntryPoint::class,
    RestAccessDeniedHandler::class,
    CorrelationIdFilter::class,
    RateLimitingFilter::class,
    AuditLogger::class,
    ApiContractSliceTestConfig::class,
)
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

class MutableStubRateLimiter : RateLimiter {
    var nextDecision: RateLimitDecision =
        RateLimitDecision(allowed = true, limit = 120L, remaining = 119L, retryAfterSeconds = 0L)

    override fun evaluate(
        bucket: String,
        clientKey: String,
        limit: Long,
        windowSeconds: Long,
    ): RateLimitDecision = nextDecision.copy(limit = limit)
}

@TestConfiguration
class ApiContractSliceTestConfig {
    @Bean
    @Primary
    fun stubJwtDecoder(): JwtDecoder = JwtDecoder { throw JwtException("Stub decoder") }

    @Bean
    @Primary
    fun stubRateLimiter(): MutableStubRateLimiter = MutableStubRateLimiter()

    @Bean
    @Primary
    fun fintechMetrics(): FintechMetrics = FintechMetrics(SimpleMeterRegistry())

    @Bean
    @Primary
    fun rateLimitProperties(): RateLimitProperties = RateLimitProperties(enabled = true)
}
