package com.spiko.fin.auth.adapter.`in`.web

import com.spiko.fin.auth.application.port.`in`.GetCurrentUserUseCase
import com.spiko.fin.auth.application.port.`in`.LoginCommand
import com.spiko.fin.auth.application.port.`in`.LoginUseCase
import com.spiko.fin.auth.application.port.`in`.LogoutCommand
import com.spiko.fin.auth.application.port.`in`.LogoutUseCase
import com.spiko.fin.auth.application.port.`in`.RefreshTokenCommand
import com.spiko.fin.auth.application.port.`in`.RefreshTokenUseCase
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.`in`.RegisterUseCase
import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * REST adapter exposing registration, RS256 login, refresh rotation, instant logout, and profile lookup.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Identity registration, RS256 JWT issuance, refresh rotation, and logout")
class AuthController(
    private val registerUseCase: RegisterUseCase,
    private val loginUseCase: LoginUseCase,
    private val refreshTokenUseCase: RefreshTokenUseCase,
    private val logoutUseCase: LogoutUseCase,
    private val getCurrentUserUseCase: GetCurrentUserUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @PostMapping("/register")
    @SecurityRequirements
    @Operation(summary = "Register a new investor account and atomically provision a 0.0000 USD cash wallet")
    fun register(
        @Valid @RequestBody request: RegisterRequest,
    ): ResponseEntity<ApiResponse<RegisterResponse>> {
        val result =
            registerUseCase.register(
                RegisterCommand(
                    email = request.email,
                    password = request.password,
                    fullName = request.fullName,
                ),
            )
        val payload =
            RegisterResponse(
                user = UserProfileResponse.from(result.user),
                cashAccountId = result.cashAccountId.value,
                currency = result.currency,
                tokens = TokenPairResponse.from(result.tokens),
            )
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(ApiResponse.ok(payload, responseWriter.buildMeta()))
    }

    @PostMapping("/login")
    @SecurityRequirements
    @Operation(summary = "Authenticate credentials and issue RS256 access + rotating refresh tokens")
    fun login(
        @Valid @RequestBody request: LoginRequest,
    ): ResponseEntity<ApiResponse<AuthResponse>> {
        val result =
            loginUseCase.login(
                LoginCommand(
                    email = request.email,
                    password = request.password,
                ),
            )
        return okAuthResponse(result.user, result.tokens)
    }

    @PostMapping("/refresh")
    @SecurityRequirements
    @Operation(summary = "Rotate refresh token (revokes entire token family on replay)")
    fun refresh(
        @Valid @RequestBody request: RefreshTokenRequest,
    ): ResponseEntity<ApiResponse<AuthResponse>> {
        val result = refreshTokenUseCase.refresh(RefreshTokenCommand(request.refreshToken))
        return okAuthResponse(result.user, result.tokens)
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke refresh session and denylist current RS256 access token JTI in Redis")
    fun logout(
        @CurrentUser currentUser: AuthenticatedUser,
        @Valid @RequestBody(required = false) request: LogoutRequest?,
    ): ResponseEntity<ApiResponse<LogoutResponse>> {
        val tokenId =
            currentUser.tokenId?.takeIf { it.isNotBlank() }
                ?: throw UnauthorizedException("Missing access token identifier.")
        val expiresAt =
            currentUser.tokenExpiresAt
                ?: throw UnauthorizedException("Missing access token expiration.")

        logoutUseCase.logout(
            LogoutCommand(
                userId = currentUser.userId,
                accessTokenId = tokenId,
                accessTokenExpiresAt = expiresAt,
                refreshToken = request?.refreshToken,
            ),
        )
        return ResponseEntity.ok(ApiResponse.ok(LogoutResponse(), responseWriter.buildMeta()))
    }

    @GetMapping("/me")
    @Operation(summary = "Return the authenticated user's profile extracted from the verified RS256 JWT")
    fun me(
        @CurrentUser currentUser: AuthenticatedUser,
    ): ResponseEntity<ApiResponse<UserProfileResponse>> {
        val user = getCurrentUserUseCase.getCurrentUser(currentUser.userId)
        return ResponseEntity.ok(ApiResponse.ok(UserProfileResponse.from(user), responseWriter.buildMeta()))
    }

    private fun okAuthResponse(
        user: User,
        tokens: AuthTokens,
    ): ResponseEntity<ApiResponse<AuthResponse>> {
        val payload =
            AuthResponse(
                user = UserProfileResponse.from(user),
                tokens = TokenPairResponse.from(tokens),
            )
        return ResponseEntity.ok(ApiResponse.ok(payload, responseWriter.buildMeta()))
    }
}
