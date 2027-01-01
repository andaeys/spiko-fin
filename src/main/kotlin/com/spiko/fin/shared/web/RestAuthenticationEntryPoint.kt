package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.SensitiveDataMasker
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.stereotype.Component

/**
 * Filter-chain 401 handler returning the unified [ApiResponse] JSON contract instead of Whitelabel HTML.
 */
@Component
class RestAuthenticationEntryPoint(
    private val errorResponseWriter: ApiErrorResponseWriter,
    private val auditLogger: AuditLogger,
) : AuthenticationEntryPoint {
    override fun commence(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authException: AuthenticationException,
    ) {
        auditLogger.logSecurityEvent(
            event = "AUTHENTICATION_REJECTED",
            outcome = "DENIED",
            details =
                mapOf(
                    "method" to SensitiveDataMasker.sanitizeForLog(request.method),
                    "path" to SensitiveDataMasker.sanitizeForLog(request.requestURI),
                ),
        )
        errorResponseWriter.writeError(
            response = response,
            errorCode = ErrorCode.UNAUTHORIZED,
        )
    }
}
