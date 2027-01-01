package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.DomainException
import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.PayloadTooLargeException
import com.spiko.fin.shared.domain.RateLimitExceededException
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.observability.SensitiveDataMasker
import com.spiko.fin.shared.persistence.SqlStateExtractor
import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import jakarta.validation.ConstraintViolationException
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * Global MVC exception handler guaranteeing every error returns the unified [ApiResponse] contract
 * with zero internal class, SQL, or stacktrace leakage.
 */
@RestControllerAdvice
class GlobalExceptionHandler(
    private val responseWriter: ApiErrorResponseWriter,
    private val fintechMetrics: FintechMetrics,
) {
    private val log = KotlinLogging.logger {}

    @ExceptionHandler(DomainException::class)
    fun handleDomainException(ex: DomainException): ResponseEntity<ApiResponse<Nothing>> {
        val code = ex.errorCode
        if (code.httpStatus >= HTTP_SERVER_ERROR_THRESHOLD) {
            log.error(ex) { "Domain server error: code=${code.name} message=${ex.message}" }
            recordSpanError(ex)
        } else {
            log.warn { "Domain rejection: code=${code.name} status=${code.httpStatus}" }
        }

        val headers = HttpHeaders()
        if (ex is RateLimitExceededException) {
            headers.set(RateLimitingFilter.HEADER_RETRY_AFTER, ex.retryAfterSeconds.coerceAtLeast(1L).toString())
        }

        return buildResponse(code, ex.message, ex.details, headers)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidationException(ex: MethodArgumentNotValidException): ResponseEntity<ApiResponse<Nothing>> {
        val details =
            ex.bindingResult.fieldErrors.map { err ->
                ErrorDetail(field = err.field, reason = err.defaultMessage ?: "Invalid value")
            }
        log.warn { "Request validation failed with ${details.size} field error(s)" }
        return buildResponse(ErrorCode.VALIDATION_FAILED, details = details)
    }

    @ExceptionHandler(ConstraintViolationException::class)
    fun handleConstraintViolation(ex: ConstraintViolationException): ResponseEntity<ApiResponse<Nothing>> {
        val details =
            ex.constraintViolations.map { violation ->
                ErrorDetail(
                    field = violation.propertyPath?.toString(),
                    reason = violation.message ?: "Constraint violated",
                )
            }
        log.warn { "Constraint validation failed with ${details.size} violation(s)" }
        return buildResponse(ErrorCode.VALIDATION_FAILED, details = details)
    }

    @ExceptionHandler(MissingRequestHeaderException::class)
    fun handleMissingHeader(ex: MissingRequestHeaderException): ResponseEntity<ApiResponse<Nothing>> {
        val sanitizedHeader = SensitiveDataMasker.sanitizeForLog(ex.headerName)
        log.warn { "Missing required header: $sanitizedHeader" }
        return buildResponse(
            errorCode = ErrorCode.MISSING_REQUIRED_HEADER,
            message = "Required header '${ex.headerName}' is missing.",
            details = listOf(ErrorDetail(field = ex.headerName, reason = "Header is required")),
        )
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleMalformedBody(ex: HttpMessageNotReadableException): ResponseEntity<ApiResponse<Nothing>> {
        if (hasCause<PayloadTooLargeException>(ex)) {
            log.warn { "Request payload exceeded maximum allowed body size." }
            return buildResponse(ErrorCode.PAYLOAD_TOO_LARGE)
        }
        log.warn { "Malformed request body: ${ex.mostSpecificCause.javaClass.simpleName}" }
        return buildResponse(ErrorCode.MALFORMED_REQUEST_BODY)
    }

    @ExceptionHandler(
        MethodArgumentTypeMismatchException::class,
        MissingServletRequestParameterException::class,
    )
    fun handleInvalidParameter(ex: Exception): ResponseEntity<ApiResponse<Nothing>> {
        val detail =
            when (ex) {
                is MethodArgumentTypeMismatchException ->
                    ErrorDetail(field = ex.name, reason = "Invalid value format")
                is MissingServletRequestParameterException ->
                    ErrorDetail(field = ex.parameterName, reason = "Query parameter is required")
                else -> ErrorDetail(reason = "Invalid parameter")
            }
        log.warn { "Invalid request parameter: ${detail.field}" }
        return buildResponse(ErrorCode.INVALID_PARAMETER, details = listOf(detail))
    }

    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNotFound(ex: NoResourceFoundException): ResponseEntity<ApiResponse<Nothing>> {
        log.warn { "Resource not found: /${SensitiveDataMasker.sanitizeForLog(ex.resourcePath)}" }
        return buildResponse(ErrorCode.RESOURCE_NOT_FOUND)
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun handleMethodNotAllowed(ex: HttpRequestMethodNotSupportedException): ResponseEntity<ApiResponse<Nothing>> {
        log.warn { "HTTP method not allowed: ${SensitiveDataMasker.sanitizeForLog(ex.method)}" }
        return buildResponse(ErrorCode.METHOD_NOT_ALLOWED)
    }

    @ExceptionHandler(AuthenticationException::class)
    fun handleAuthentication(ex: AuthenticationException): ResponseEntity<ApiResponse<Nothing>> {
        log.warn { "Authentication failed: ${ex.javaClass.simpleName}" }
        return buildResponse(ErrorCode.UNAUTHORIZED)
    }

    @ExceptionHandler(AccessDeniedException::class)
    fun handleAccessDenied(ex: AccessDeniedException): ResponseEntity<ApiResponse<Nothing>> {
        log.warn { "Access denied: ${ex.javaClass.simpleName}" }
        return buildResponse(ErrorCode.FORBIDDEN)
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException::class)
    fun handleOptimisticLock(ex: ObjectOptimisticLockingFailureException): ResponseEntity<ApiResponse<Nothing>> {
        log.warn { "Optimistic lock conflict on ${ex.persistentClassName ?: "entity"}" }
        return buildResponse(ErrorCode.CONCURRENT_MODIFICATION)
    }

    @ExceptionHandler(
        PessimisticLockingFailureException::class,
        CannotAcquireLockException::class,
    )
    fun handlePessimisticLock(ex: Exception): ResponseEntity<ApiResponse<Nothing>> {
        fintechMetrics.recordLockContention("database_row")
        log.warn { "Pessimistic lock contention: ${ex.javaClass.simpleName}" }
        return buildResponse(ErrorCode.LOCK_CONTENTION)
    }

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleDataIntegrityViolation(ex: DataIntegrityViolationException): ResponseEntity<ApiResponse<Nothing>> {
        val sqlState = SqlStateExtractor.findSqlState(ex)
        return when (sqlState) {
            SqlStateExtractor.SQLSTATE_UNIQUE_VIOLATION, null -> {
                log.warn { "Data integrity violation: ${ex.mostSpecificCause.javaClass.simpleName} sqlState=$sqlState" }
                buildResponse(ErrorCode.RESOURCE_ALREADY_EXISTS)
            }
            else -> {
                log.error(ex) { "Database integrity constraint failure: sqlState=$sqlState" }
                recordSpanError(ex)
                buildResponse(ErrorCode.INTERNAL_SERVER_ERROR)
            }
        }
    }

    private inline fun <reified T : Throwable> hasCause(root: Throwable): Boolean {
        val visited = mutableSetOf<Throwable>()
        var current: Throwable? = root
        while (current != null && visited.add(current) && visited.size <= MAX_CAUSE_DEPTH) {
            if (current is T) {
                return true
            }
            current = current.cause
        }
        return false
    }

    @ExceptionHandler(Exception::class)
    fun handleUnexpectedException(ex: Exception): ResponseEntity<ApiResponse<Nothing>> {
        log.error(ex) { "Unhandled internal server error" }
        recordSpanError(ex)
        return buildResponse(ErrorCode.INTERNAL_SERVER_ERROR)
    }

    private fun buildResponse(
        errorCode: ErrorCode,
        message: String = errorCode.defaultMessage,
        details: List<ErrorDetail> = emptyList(),
        headers: HttpHeaders = HttpHeaders.EMPTY,
    ): ResponseEntity<ApiResponse<Nothing>> {
        val body = responseWriter.buildErrorEnvelope(errorCode = errorCode, message = message, details = details)
        return ResponseEntity
            .status(errorCode.httpStatus)
            .headers(headers)
            .body(body)
    }

    private fun recordSpanError(ex: Throwable) {
        val span = Span.current()
        if (span.spanContext.isValid) {
            span.recordException(ex)
            span.setStatus(StatusCode.ERROR)
        }
    }

    companion object {
        private const val HTTP_SERVER_ERROR_THRESHOLD = 500
        private const val MAX_CAUSE_DEPTH = 16
    }
}
