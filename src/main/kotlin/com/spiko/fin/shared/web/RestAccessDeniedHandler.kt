package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.SensitiveDataMasker
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.stereotype.Component

/**
 * Filter-chain 403 handler returning the unified [ApiResponse] JSON contract instead of Whitelabel HTML.
 */
@Component
class RestAccessDeniedHandler(
    private val errorResponseWriter: ApiErrorResponseWriter,
    private val auditLogger: AuditLogger,
) : AccessDeniedHandler {
    override fun handle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        accessDeniedException: AccessDeniedException,
    ) {
        auditLogger.logSecurityEvent(
            event = "AUTHORIZATION_REJECTED",
            outcome = "FORBIDDEN",
            actorId = request.userPrincipal?.name?.let { SensitiveDataMasker.sanitizeForLog(it) },
            details =
                mapOf(
                    "method" to SensitiveDataMasker.sanitizeForLog(request.method),
                    "path" to SensitiveDataMasker.sanitizeForLog(request.requestURI),
                ),
        )
        errorResponseWriter.writeError(
            response = response,
            errorCode = ErrorCode.FORBIDDEN,
        )
    }
}
