package com.spiko.fin.shared.observability

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component

/**
 * Structured security and financial audit logger.
 * All detail values are passed through [SensitiveDataMasker] to guarantee zero PII/secret leakage.
 */
@Component
class AuditLogger {
    private val auditLog = KotlinLogging.logger("com.spiko.fin.audit")

    fun logSecurityEvent(
        event: String,
        outcome: String,
        actorId: String? = null,
        details: Map<String, Any?> = emptyMap(),
    ) {
        val sanitized = SensitiveDataMasker.maskMap(details)
        auditLog.warn {
            "audit_type=SECURITY event=$event outcome=$outcome actorId=${actorId ?: "anonymous"} details=$sanitized"
        }
    }

    fun logFinancialEvent(
        event: String,
        outcome: String,
        actorId: String,
        referenceId: String,
        details: Map<String, Any?> = emptyMap(),
    ) {
        val sanitized = SensitiveDataMasker.maskMap(details)
        auditLog.info {
            "audit_type=FINANCIAL event=$event outcome=$outcome actorId=$actorId " +
                "referenceId=$referenceId details=$sanitized"
        }
    }

    companion object {
        const val DEFAULT_MAX_REFERENCE_LENGTH = 64
        private val CONTROL_CHAR_REGEX = Regex("[\\r\\n\\t\\p{Cntrl}]")

        fun sanitizeReferenceId(
            rawReferenceId: String?,
            maxLength: Int = DEFAULT_MAX_REFERENCE_LENGTH,
        ): String =
            rawReferenceId
                ?.replace(CONTROL_CHAR_REGEX, "")
                ?.take(maxLength)
                ?: "missing"
    }
}
