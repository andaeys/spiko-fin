package com.spiko.fin.unit.shared

import com.spiko.fin.shared.observability.SensitiveDataMasker
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("SensitiveDataMasker Unit Tests")
class SensitiveDataMaskerTest {
    @Test
    fun `maskEmail preserves domain while masking local part`() {
        assertThat(SensitiveDataMasker.maskEmail("alice.investor@spiko.io")).isEqualTo("a***r@spiko.io")
        assertThat(SensitiveDataMasker.maskEmail("ab@spiko.io")).isEqualTo("a***@spiko.io")
        assertThat(SensitiveDataMasker.maskEmail("invalid-email")).isEqualTo(SensitiveDataMasker.REDACTED)
    }

    @Test
    fun `maskText redacts Bearer JWTs, tokens, passwords, and emails`() {
        val fakeJwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0NSJ9.signaturepart12345"
        val raw =
            "Authorization: Bearer $fakeJwt, password=\"SuperSecret99!\", " +
                "refreshToken=opaque_token_xyz email=alice.investor@spiko.io"

        val masked = SensitiveDataMasker.maskText(raw)

        assertThat(masked).doesNotContain(fakeJwt)
        assertThat(masked).doesNotContain("SuperSecret99!")
        assertThat(masked).doesNotContain("opaque_token_xyz")
        assertThat(masked).doesNotContain("alice.investor@spiko.io")
        assertThat(masked).contains("Bearer [REDACTED]")
        assertThat(masked).contains("a***r@spiko.io")
    }

    @Test
    fun `maskMap redacts sensitive keys recursively and masks nested emails`() {
        val payload =
            mapOf(
                "userId" to "usr-123",
                "passwordHash" to "argon2hash",
                "refreshToken" to "rt-999",
                "email" to "bob@example.com",
                "nested" to mapOf("apiKey" to "secret-key-123", "status" to "ACTIVE"),
            )

        val masked = SensitiveDataMasker.maskMap(payload)

        assertThat(masked["userId"]).isEqualTo("usr-123")
        assertThat(masked["passwordHash"]).isEqualTo(SensitiveDataMasker.REDACTED)
        assertThat(masked["refreshToken"]).isEqualTo(SensitiveDataMasker.REDACTED)
        assertThat(masked["email"]).isEqualTo("b***b@example.com")

        @Suppress("UNCHECKED_CAST")
        val nested = masked["nested"] as Map<String, Any?>
        assertThat(nested["apiKey"]).isEqualTo(SensitiveDataMasker.REDACTED)
        assertThat(nested["status"]).isEqualTo("ACTIVE")
    }

    @Test
    fun `sanitizeForLog strips ANSI escapes, CRLF, control chars, truncates, and handles null`() {
        val raw = "\u001B[31mERROR\u001B[0m /api/v1/x\r\nINFO forged=true\t\u0000!"
        assertThat(SensitiveDataMasker.sanitizeForLog(raw)).isEqualTo("ERROR /api/v1/xINFO forged=true!")
        assertThat(SensitiveDataMasker.sanitizeForLog("a".repeat(200))).hasSize(128)
        assertThat(SensitiveDataMasker.sanitizeForLog("a".repeat(200), maxLength = 32)).hasSize(32)
        assertThat(SensitiveDataMasker.sanitizeForLog(null)).isEqualTo("missing")
    }
}
