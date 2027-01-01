package com.spiko.fin.slice

import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.LockContentionException
import com.spiko.fin.shared.domain.PayloadTooLargeException
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.NotBlank
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.http.MediaType
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.mock.http.MockHttpInputMessage
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.sql.SQLException
import java.util.UUID

@WebMvcTest(controllers = [ExceptionProbeController::class])
@Import(SpikoWebMvcSliceSupportConfig::class)
@ActiveProfiles("test")
@DisplayName("GlobalExceptionHandler WebMvc Slice Tests")
class GlobalExceptionHandlerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `maps domain non-retryable and retryable exceptions to exact ApiResponse contracts`() {
        mockMvc
            .get("/api/v1/test-errors/insufficient-funds")
            .andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("INSUFFICIENT_FUNDS") }
                jsonPath("$.error.retryable") { value(false) }
            }

        mockMvc
            .get("/api/v1/test-errors/lock-contention")
            .andExpect {
                status { isConflict() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("LOCK_CONTENTION") }
                jsonPath("$.error.retryable") { value(true) }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `maps Bean Validation errors, missing headers, malformed JSON, and bad path UUIDs cleanly`() {
        mockMvc
            .post("/api/v1/test-errors/validate") {
                header("Idempotency-Key", "idem-123")
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"","amount":"-5"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.retryable") { value(false) }
                jsonPath("$.error.details.length()") { value(2) }
            }

        mockMvc
            .post("/api/v1/test-errors/validate") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"code":"SPIKO-GOLD","amount":"100.00"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/test-errors/validate") {
                header("Idempotency-Key", "idem-123")
                contentType = MediaType.APPLICATION_JSON
                content = """{"broken-json"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MALFORMED_REQUEST_BODY") }
            }

        mockMvc
            .get("/api/v1/test-errors/uuid/not-a-uuid")
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("INVALID_PARAMETER") }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `maps method not allowed, missing route, optimistic lock, and duplicate integrity errors cleanly`() {
        mockMvc
            .post("/api/v1/test-errors/insufficient-funds")
            .andExpect {
                status { isMethodNotAllowed() }
                jsonPath("$.error.code") { value("METHOD_NOT_ALLOWED") }
            }

        mockMvc
            .get("/api/v1/test-errors/unknown-route-xyz")
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
            }

        mockMvc
            .get("/api/v1/test-errors/optimistic-lock")
            .andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("CONCURRENT_MODIFICATION") }
                jsonPath("$.error.retryable") { value(true) }
            }

        mockMvc
            .get("/api/v1/test-errors/pessimistic-lock")
            .andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("LOCK_CONTENTION") }
                jsonPath("$.error.retryable") { value(true) }
            }

        mockMvc
            .get("/api/v1/test-errors/duplicate-key")
            .andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("RESOURCE_ALREADY_EXISTS") }
                jsonPath("$.error.retryable") { value(false) }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `maps PostgreSQL SQLState integrity codes to 409 for unique and safe 500 for check not-null and fk`() {
        mockMvc
            .get("/api/v1/test-errors/sql-unique-violation")
            .andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("RESOURCE_ALREADY_EXISTS") }
                jsonPath("$.error.retryable") { value(false) }
            }

        listOf(
            "sql-numeric-out-of-range",
            "sql-check-violation",
            "sql-not-null-violation",
            "sql-fk-violation",
        ).forEach { path ->
            mockMvc
                .get("/api/v1/test-errors/$path")
                .andExpect {
                    status { isInternalServerError() }
                    jsonPath("$.error.code") { value("INTERNAL_SERVER_ERROR") }
                    jsonPath("$.error.retryable") { value(true) }
                    jsonPath("$.error.message") { value("An unexpected internal error occurred. Please retry later.") }
                }
        }

        mockMvc
            .get("/api/v1/test-errors/wrapped-payload-too-large")
            .andExpect {
                status { isPayloadTooLarge() }
                jsonPath("$.error.code") { value("PAYLOAD_TOO_LARGE") }
                jsonPath("$.error.retryable") { value(false) }
            }
    }

    @Test
    @WithMockUser(roles = ["INVESTOR"])
    fun `returns safe 500 ApiResponse without leaking internal exception class, SQL, or stack trace`() {
        mockMvc
            .get("/api/v1/test-errors/unexpected-crash")
            .andExpect {
                status { isInternalServerError() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("INTERNAL_SERVER_ERROR") }
                jsonPath("$.error.retryable") { value(true) }
                jsonPath("$.error.message") { value("An unexpected internal error occurred. Please retry later.") }
            }
    }
}

@RestController
@RequestMapping("/api/v1/test-errors")
class ExceptionProbeController {
    @GetMapping("/insufficient-funds")
    fun insufficientFunds(): Unit = throw InsufficientFundsException("Balance 50.00 USD < 100.00 USD")

    @GetMapping("/lock-contention")
    fun lockContention(): Unit = throw LockContentionException()

    @PostMapping("/validate")
    fun validate(
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody body: ValidatedProbeRequest,
    ): String = "$idempotencyKey:${body.code}"

    @GetMapping("/uuid/{id}")
    fun parseUuid(
        @PathVariable id: UUID,
    ): String = id.toString()

    @GetMapping("/optimistic-lock")
    fun optimisticLock(): Unit = throw ObjectOptimisticLockingFailureException("CashAccountJpaEntity", "id-1")

    @GetMapping("/pessimistic-lock")
    fun pessimisticLock(): Unit = throw PessimisticLockingFailureException("SQL 55P03 lock_timeout")

    @GetMapping("/duplicate-key")
    fun duplicateKey(): Unit = throw DataIntegrityViolationException("duplicate key violates uk_users_email")

    @GetMapping("/sql-unique-violation")
    fun sqlUniqueViolation(): Unit =
        throw DataIntegrityViolationException("unique violation", SQLException("uk_users_email", "23505"))

    @GetMapping("/sql-numeric-out-of-range")
    fun sqlNumericOutOfRange(): Unit =
        throw DataIntegrityViolationException("numeric overflow", SQLException("value out of range", "22003"))

    @GetMapping("/wrapped-payload-too-large")
    fun wrappedPayloadTooLarge(): Unit =
        throw HttpMessageNotReadableException(
            "body too large",
            PayloadTooLargeException(),
            MockHttpInputMessage(ByteArray(0)),
        )

    @GetMapping("/sql-check-violation")
    fun sqlCheckViolation(): Unit =
        throw DataIntegrityViolationException("check violation", SQLException("chk_orders_math", "23514"))

    @GetMapping("/sql-not-null-violation")
    fun sqlNotNullViolation(): Unit =
        throw DataIntegrityViolationException("not null violation", SQLException("null value in column x", "23502"))

    @GetMapping("/sql-fk-violation")
    fun sqlFkViolation(): Unit =
        throw DataIntegrityViolationException("fk violation", SQLException("fk_orders_user", "23503"))

    @GetMapping("/unexpected-crash")
    fun unexpectedCrash(): Unit = error("SELECT * FROM secret_table WHERE password_hash = 'internal-leak'")
}

data class ValidatedProbeRequest(
    @field:NotBlank(message = "Product code is required")
    val code: String = "",
    @field:DecimalMin(value = "0.01", message = "Amount must be >= 0.01")
    val amount: BigDecimal = BigDecimal.ZERO,
)
