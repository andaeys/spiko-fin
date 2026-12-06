package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.ErrorDetail
import io.opentelemetry.api.trace.Span
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets

/**
 * Shared response envelope builder and JSON writer used across servlet filters,
 * Spring Security handlers, and [GlobalExceptionHandler] to eliminate serialization duplication.
 */
@Component
class ApiErrorResponseWriter(
    private val objectMapper: ObjectMapper,
    private val clockProvider: ClockProvider,
) {
    fun buildMeta(pagination: PaginationMeta? = null): ApiMeta =
        ApiMeta(
            timestamp = clockProvider.now(),
            requestId = MDC.get(CorrelationIdFilter.MDC_REQUEST_ID),
            traceId = resolveTraceId(),
            pagination = pagination,
        )

    fun buildErrorEnvelope(
        errorCode: ErrorCode,
        message: String = errorCode.defaultMessage,
        details: List<ErrorDetail> = emptyList(),
    ): ApiResponse<Nothing> =
        ApiResponse.error(
            errorCode = errorCode,
            message = message,
            details = details,
            meta = buildMeta(),
        )

    fun writeError(
        response: HttpServletResponse,
        errorCode: ErrorCode,
        message: String = errorCode.defaultMessage,
        details: List<ErrorDetail> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        if (response.isCommitted) {
            return
        }
        response.status = errorCode.httpStatus
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        extraHeaders.forEach { (name, value) -> response.setHeader(name, value) }

        val envelope = buildErrorEnvelope(errorCode = errorCode, message = message, details = details)
        objectMapper.writeValue(response.outputStream, envelope)
    }

    private fun resolveTraceId(): String? {
        val mdcTraceId = MDC.get(MDC_TRACE_ID)?.takeIf { it.isNotBlank() }
        if (mdcTraceId != null) {
            return mdcTraceId
        }
        val spanContext = Span.current().spanContext
        return if (spanContext.isValid) spanContext.traceId else null
    }

    companion object {
        const val MDC_TRACE_ID = "traceId"
    }
}
