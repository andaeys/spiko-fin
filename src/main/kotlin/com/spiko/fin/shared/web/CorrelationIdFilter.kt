package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.UuidV7
import io.opentelemetry.api.trace.Span
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Populates MDC with requestId (and propagates X-Request-Id / X-Trace-Id response headers)
 * for every incoming HTTP request before security and controller filters run.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class CorrelationIdFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val requestId = resolveRequestId(request.getHeader(HEADER_REQUEST_ID))
        MDC.put(MDC_REQUEST_ID, requestId)
        response.setHeader(HEADER_REQUEST_ID, requestId)

        val spanContext = Span.current().spanContext
        if (spanContext.isValid) {
            response.setHeader(HEADER_TRACE_ID, spanContext.traceId)
        }

        try {
            filterChain.doFilter(request, response)
        } finally {
            MDC.remove(MDC_REQUEST_ID)
            MDC.remove(MDC_USER_ID)
        }
    }

    private fun resolveRequestId(incomingHeader: String?): String {
        val sanitized = incomingHeader?.trim()
        return if (!sanitized.isNullOrEmpty() && VALID_REQUEST_ID_REGEX.matches(sanitized)) {
            sanitized
        } else {
            "req-${UuidV7.next()}"
        }
    }

    companion object {
        const val HEADER_REQUEST_ID = "X-Request-Id"
        const val HEADER_TRACE_ID = "X-Trace-Id"
        const val MDC_REQUEST_ID = "requestId"
        const val MDC_USER_ID = "userId"
        private val VALID_REQUEST_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")
    }
}
