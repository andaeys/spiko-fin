package com.spiko.fin.unit.auth

import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.GeneratedRefreshToken
import com.spiko.fin.auth.domain.IssuedAccessToken
import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

@DisplayName("Auth Domain Unit Tests")
class AuthDomainTest {
    private val now = Instant.parse("2026-12-08T10:00:00Z")

    @Test
    fun `User createInvestor normalizes email and fullName and sets active investor defaults`() {
        val user =
            User.createInvestor(
                email = "  Alice.Smith@Spiko.FIN  ",
                passwordHash = "\$argon2id\$hash",
                fullName = "  Alice Smith  ",
                now = now,
            )

        assertThat(user.email).isEqualTo("alice.smith@spiko.fin")
        assertThat(user.fullName).isEqualTo("Alice Smith")
        assertThat(user.role).isEqualTo(Role.INVESTOR)
        assertThat(user.status).isEqualTo(UserStatus.ACTIVE)
        assertThat(user.isActive()).isTrue()
        assertThat(user.createdAt).isEqualTo(now)
        assertThat(user.toString())
            .doesNotContain("\$argon2id\$hash")
            .doesNotContain("alice.smith@spiko.fin")
            .doesNotContain("Alice Smith")
            .contains("[REDACTED]")
    }

    @Test
    fun `User validation rejects invalid email, blank or out-of-range fullName and password`() {
        assertThatThrownBy { User.normalizeEmail("not-an-email") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.normalizeEmail("   ") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.normalizeEmail("${"a".repeat(250)}@spiko.fin") }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { User.normalizeFullName("A") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.normalizeFullName("A".repeat(256)) }
            .isInstanceOf(ValidationException::class.java)

        assertThatThrownBy { User.validateRawPassword("short") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.validateRawPassword("        ") }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.validateRawPassword("P".repeat(129)) }
            .isInstanceOf(ValidationException::class.java)
        assertThatThrownBy { User.createInvestor("a@b.co", "   ", "Ada Lovelace", now) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `User isActive returns false when status is SUSPENDED or LOCKED`() {
        val base = User.createInvestor("ada@spiko.fin", "hash", "Ada Lovelace", now)
        assertThat(base.copy(status = UserStatus.SUSPENDED).isActive()).isFalse()
        assertThat(base.copy(status = UserStatus.LOCKED).isActive()).isFalse()
    }

    @Test
    fun `RefreshToken issue validates hash length and TTL, tracks expiry boundary and revoke`() {
        val validHash = "a".repeat(RefreshToken.SHA256_HEX_LENGTH)
        val userId = UserId.generate()
        val familyId = UUID.randomUUID()
        val token =
            RefreshToken.issue(
                userId = userId,
                tokenHash = validHash,
                now = now,
                ttl = Duration.ofHours(1),
                tokenFamilyId = familyId,
            )

        assertThat(token.userId).isEqualTo(userId)
        assertThat(token.tokenFamilyId).isEqualTo(familyId)
        assertThat(token.revoked).isFalse()
        assertThat(token.expiresAt).isEqualTo(now.plusSeconds(3600))
        assertThat(token.isExpired(now.plusSeconds(3599))).isFalse()
        assertThat(token.isExpired(now.plusSeconds(3600))).isTrue()
        assertThat(token.revoke().revoked).isTrue()
        assertThat(token.toString()).doesNotContain(validHash).contains("[REDACTED]")

        assertThatThrownBy { RefreshToken.issue(userId, "short", now, Duration.ofHours(1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { RefreshToken.issue(userId, validHash, now, Duration.ZERO) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { RefreshToken.issue(userId, validHash, now, Duration.ofSeconds(-5)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `token value objects redact secret fields in toString`() {
        val issued = IssuedAccessToken("secret.jwt.token", "jti-1", now, 900)
        val generated = GeneratedRefreshToken("raw-refresh-secret", "hash-refresh-secret")
        val pair = AuthTokens("secret.jwt.token", "raw-refresh-secret", expiresInSeconds = 900)

        assertThat(issued.toString()).doesNotContain("secret.jwt.token").contains("[REDACTED]")
        assertThat(generated.toString())
            .doesNotContain("raw-refresh-secret")
            .doesNotContain("hash-refresh-secret")
            .contains("[REDACTED]")
        assertThat(pair.toString())
            .doesNotContain("secret.jwt.token")
            .doesNotContain("raw-refresh-secret")
            .contains("Bearer")
    }
}
