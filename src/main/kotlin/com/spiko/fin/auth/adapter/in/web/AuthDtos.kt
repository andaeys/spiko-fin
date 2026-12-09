package com.spiko.fin.auth.adapter.`in`.web

import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.User
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class RegisterRequest(
    @field:NotBlank(message = "Email is required")
    @field:Email(message = "Must be a valid email address")
    @field:Size(max = User.MAX_EMAIL_LENGTH, message = "Email must not exceed ${User.MAX_EMAIL_LENGTH} characters")
    val email: String = "",
    @field:NotBlank(message = "Password is required")
    @field:Size(
        min = User.MIN_PASSWORD_LENGTH,
        max = User.MAX_PASSWORD_LENGTH,
        message = "Password must be between ${User.MIN_PASSWORD_LENGTH} and ${User.MAX_PASSWORD_LENGTH} characters",
    )
    val password: String = "",
    @field:NotBlank(message = "Full name is required")
    @field:Size(
        min = User.MIN_FULL_NAME_LENGTH,
        max = User.MAX_FULL_NAME_LENGTH,
        message = "Full name must be between ${User.MIN_FULL_NAME_LENGTH} and ${User.MAX_FULL_NAME_LENGTH} characters",
    )
    val fullName: String = "",
) {
    override fun toString(): String =
        "RegisterRequest(email='[REDACTED]', password='[REDACTED]', fullName='[REDACTED]')"
}

data class LoginRequest(
    @field:NotBlank(message = "Email is required")
    @field:Email(message = "Must be a valid email address")
    @field:Size(max = User.MAX_EMAIL_LENGTH, message = "Email must not exceed ${User.MAX_EMAIL_LENGTH} characters")
    val email: String = "",
    @field:NotBlank(message = "Password is required")
    @field:Size(max = User.MAX_PASSWORD_LENGTH, message = "Password length invalid")
    val password: String = "",
) {
    override fun toString(): String = "LoginRequest(email='[REDACTED]', password='[REDACTED]')"
}

data class RefreshTokenRequest(
    @field:NotBlank(message = "Refresh token is required")
    @field:Size(max = MAX_REFRESH_TOKEN_LENGTH, message = "Refresh token length invalid")
    val refreshToken: String = "",
) {
    override fun toString(): String = "RefreshTokenRequest(refreshToken='[REDACTED]')"

    companion object {
        private const val MAX_REFRESH_TOKEN_LENGTH = 256
    }
}

data class LogoutRequest(
    @field:Size(max = MAX_REFRESH_TOKEN_LENGTH, message = "Refresh token length invalid")
    val refreshToken: String? = null,
) {
    override fun toString(): String = "LogoutRequest(refreshToken='[REDACTED]')"

    companion object {
        private const val MAX_REFRESH_TOKEN_LENGTH = 256
    }
}

data class UserProfileResponse(
    val id: UUID,
    val email: String,
    val fullName: String,
    val role: String,
    val status: String,
    val createdAt: Instant,
) {
    override fun toString(): String =
        "UserProfileResponse(id=$id, email='[REDACTED]', fullName='[REDACTED]', " +
            "role='$role', status='$status', createdAt=$createdAt)"

    companion object {
        fun from(user: User): UserProfileResponse =
            UserProfileResponse(
                id = user.id.value,
                email = user.email,
                fullName = user.fullName,
                role = user.role.name,
                status = user.status.name,
                createdAt = user.createdAt,
            )
    }
}

data class TokenPairResponse(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String,
    val expiresInSeconds: Long,
) {
    override fun toString(): String =
        "TokenPairResponse(accessToken='[REDACTED]', refreshToken='[REDACTED]', " +
            "tokenType='$tokenType', expiresInSeconds=$expiresInSeconds)"

    companion object {
        fun from(tokens: AuthTokens): TokenPairResponse =
            TokenPairResponse(
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken,
                tokenType = tokens.tokenType,
                expiresInSeconds = tokens.expiresInSeconds,
            )
    }
}

data class RegisterResponse(
    val user: UserProfileResponse,
    val cashAccountId: UUID,
    val currency: String,
    val tokens: TokenPairResponse,
)

data class AuthResponse(
    val user: UserProfileResponse,
    val tokens: TokenPairResponse,
)

data class LogoutResponse(
    val loggedOut: Boolean = true,
)
