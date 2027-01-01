package com.spiko.fin.shared.observability

/**
 * Redacts PII, credentials, JWTs, and secrets before structured logs leave the process.
 */
object SensitiveDataMasker {
    const val REDACTED: String = "[REDACTED]"
    const val DEFAULT_MAX_LOG_LENGTH: Int = 128
    private const val MIN_VISIBLE_PREFIX = 1
    private const val SHORT_LOCAL_PART_LENGTH = 2

    private const val QUOTE_GROUP_INDEX = 3

    private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[0-9;]*[A-Za-z]")
    private val CONTROL_CHAR_REGEX = Regex("[\\r\\n\\t\\p{Cntrl}]")

    private val SENSITIVE_KEY_TOKENS =
        setOf(
            "password",
            "passphrase",
            "secret",
            "token",
            "authorization",
            "cookie",
            "apikey",
            "api_key",
            "privatekey",
            "private_key",
            "credential",
        )

    private val BEARER_REGEX = Regex("""(?i)\b(Bearer)\s+[A-Za-z0-9\-._~+/]+=*""")
    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""")
    private val KEY_VALUE_SECRET_REGEX =
        Regex(
            """(?i)\b(password|passwordHash|refreshToken|accessToken|""" +
                """token|secret|apiKey|authorization)\s*([=:])\s*("?)(?!Bearer\b|\[REDACTED\])([^",\s}]+)\3""",
        )
    private val EMAIL_REGEX = Regex("""\b([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\.[A-Za-z]{2,})\b""")

    fun maskEmail(email: String): String {
        val trimmed = email.trim()
        val atIndex = trimmed.indexOf('@')
        if (atIndex <= 0 || atIndex == trimmed.lastIndex) {
            return REDACTED
        }
        val local = trimmed.substring(0, atIndex)
        val domain = trimmed.substring(atIndex + 1)
        val maskedLocal =
            if (local.length <= SHORT_LOCAL_PART_LENGTH) {
                "${local.take(MIN_VISIBLE_PREFIX)}***"
            } else {
                "${local.first()}***${local.last()}"
            }
        return "$maskedLocal@$domain"
    }

    fun maskText(input: String): String {
        var result = BEARER_REGEX.replace(input, "$1 $REDACTED")
        result = JWT_REGEX.replace(result, REDACTED)
        result =
            KEY_VALUE_SECRET_REGEX.replace(result) { match ->
                val key = match.groupValues[1]
                val separator = match.groupValues[2]
                val quote = match.groupValues[QUOTE_GROUP_INDEX]
                "$key$separator$quote$REDACTED$quote"
            }
        result = EMAIL_REGEX.replace(result) { match -> maskEmail(match.value) }
        return result
    }

    fun maskMap(data: Map<String, Any?>): Map<String, Any?> =
        data.mapValues { (key, value) ->
            when {
                isSensitiveKey(key) -> REDACTED
                value is String && key.contains("email", ignoreCase = true) -> maskEmail(value)
                value is String -> maskText(value)
                value is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    maskMap(value as Map<String, Any?>)
                }
                else -> value
            }
        }

    fun sanitizeForLog(
        value: String?,
        maxLength: Int = DEFAULT_MAX_LOG_LENGTH,
    ): String {
        if (value == null) {
            return "missing"
        }
        return value
            .replace(ANSI_ESCAPE_REGEX, "")
            .replace(CONTROL_CHAR_REGEX, "")
            .take(maxLength.coerceAtLeast(0))
    }

    private fun isSensitiveKey(key: String): Boolean {
        val normalized = key.lowercase().replace("-", "").replace("_", "")
        return SENSITIVE_KEY_TOKENS.any { token ->
            normalized.contains(token.replace("_", ""))
        }
    }
}
