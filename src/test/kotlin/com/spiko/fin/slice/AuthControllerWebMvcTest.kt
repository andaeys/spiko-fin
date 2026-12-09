package com.spiko.fin.slice

import com.spiko.fin.auth.adapter.`in`.web.AuthController
import com.spiko.fin.auth.application.port.`in`.GetCurrentUserUseCase
import com.spiko.fin.auth.application.port.`in`.LoginCommand
import com.spiko.fin.auth.application.port.`in`.LoginResult
import com.spiko.fin.auth.application.port.`in`.LoginUseCase
import com.spiko.fin.auth.application.port.`in`.LogoutCommand
import com.spiko.fin.auth.application.port.`in`.LogoutUseCase
import com.spiko.fin.auth.application.port.`in`.RefreshTokenCommand
import com.spiko.fin.auth.application.port.`in`.RefreshTokenUseCase
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.`in`.RegisterResult
import com.spiko.fin.auth.application.port.`in`.RegisterUseCase
import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.config.JacksonConfig
import com.spiko.fin.shared.config.ObservabilityConfig
import com.spiko.fin.shared.config.SecurityConfig
import com.spiko.fin.shared.config.WebMvcConfig
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.TokenReuseDetectedException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.GlobalExceptionHandler
import com.spiko.fin.shared.web.RateLimitingFilter
import com.spiko.fin.shared.web.RestAccessDeniedHandler
import com.spiko.fin.shared.web.RestAuthenticationEntryPoint
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [AuthController::class])
@Import(
    SecurityConfig::class,
    WebMvcConfig::class,
    JacksonConfig::class,
    ObservabilityConfig::class,
    GlobalExceptionHandler::class,
    ApiErrorResponseWriter::class,
    RestAuthenticationEntryPoint::class,
    RestAccessDeniedHandler::class,
    CorrelationIdFilter::class,
    RateLimitingFilter::class,
    AuditLogger::class,
    ApiContractSliceTestConfig::class,
    AuthControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("AuthController WebMvc Slice Tests")
class AuthControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var registerUseCase: RegisterUseCase

    @Autowired
    private lateinit var loginUseCase: LoginUseCase

    @Autowired
    private lateinit var refreshTokenUseCase: RefreshTokenUseCase

    @Autowired
    private lateinit var logoutUseCase: LogoutUseCase

    @Autowired
    private lateinit var getCurrentUserUseCase: GetCurrentUserUseCase

    @Test
    fun `register returns 201 Created with ApiResponse envelope and cashAccountId`() {
        val userId = UserId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"))
        val accountId = AccountId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-2f2e3a4b5c6d"))
        val now = Instant.parse("2026-12-08T10:00:00Z")
        every { registerUseCase.register(any<RegisterCommand>()) } returns
            RegisterResult(
                user =
                    User(
                        id = userId,
                        email = "investor@spiko.fin",
                        passwordHash = "hash",
                        fullName = "Ada Lovelace",
                        role = Role.INVESTOR,
                        status = UserStatus.ACTIVE,
                        createdAt = now,
                    ),
                cashAccountId = accountId,
                currency = "USD",
                tokens =
                    AuthTokens(
                        accessToken = "jwt-access",
                        refreshToken = "opaque-refresh",
                        expiresInSeconds = 900,
                    ),
            )

        mockMvc
            .post("/api/v1/auth/register") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"investor@spiko.fin","password":"StrongPassword123!","fullName":"Ada Lovelace"}"""
            }.andExpect {
                status { isCreated() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.user.email") { value("investor@spiko.fin") }
                jsonPath("$.data.user.role") { value("INVESTOR") }
                jsonPath("$.data.cashAccountId") { value(accountId.toString()) }
                jsonPath("$.data.currency") { value("USD") }
                jsonPath("$.data.tokens.accessToken") { value("jwt-access") }
                jsonPath("$.data.tokens.tokenType") { value("Bearer") }
            }
    }

    @Test
    fun `register rejects invalid payload with 400 VALIDATION_FAILED`() {
        mockMvc
            .post("/api/v1/auth/register") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"not-an-email","password":"short","fullName":""}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(4) }
            }
    }

    @Test
    fun `register maps ResourceAlreadyExistsException to 409 RESOURCE_ALREADY_EXISTS`() {
        every { registerUseCase.register(any()) } throws ResourceAlreadyExistsException("Email already registered.")

        mockMvc
            .post("/api/v1/auth/register") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"dup@spiko.fin","password":"StrongPassword123!","fullName":"Ada Lovelace"}"""
            }.andExpect {
                status { isConflict() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("RESOURCE_ALREADY_EXISTS") }
                jsonPath("$.error.retryable") { value(false) }
            }
    }

    @Test
    fun `refresh maps TokenReuseDetectedException to 401 TOKEN_REUSE_DETECTED`() {
        every { refreshTokenUseCase.refresh(any<RefreshTokenCommand>()) } throws TokenReuseDetectedException()

        mockMvc
            .post("/api/v1/auth/refresh") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"refreshToken":"replayed-token"}"""
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("TOKEN_REUSE_DETECTED") }
                jsonPath("$.error.retryable") { value(false) }
            }
    }

    @Test
    fun `me binds @CurrentUser strictly from verified JWT principal`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val expiresAt = Instant.parse("2026-12-08T12:00:00Z")
        every { getCurrentUserUseCase.getCurrentUser(UserId(userId)) } returns
            User(
                id = UserId(userId),
                email = "me@spiko.fin",
                passwordHash = "hash",
                fullName = "Grace Hopper",
                role = Role.INVESTOR,
                status = UserStatus.ACTIVE,
                createdAt = Instant.parse("2026-12-08T09:00:00Z"),
            )

        mockMvc
            .get("/api/v1/auth/me") {
                with(investorJwt(userId, "jti-me-001", expiresAt))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.id") { value(userId.toString()) }
                jsonPath("$.data.email") { value("me@spiko.fin") }
            }
    }

    @Test
    fun `logout extracts userId, jti, and exp from verified JWT principal`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val expiresAt = Instant.parse("2026-12-08T12:00:00Z")
        val logoutSlot = slot<LogoutCommand>()
        every { logoutUseCase.logout(capture(logoutSlot)) } just Runs

        mockMvc
            .post("/api/v1/auth/logout") {
                with(investorJwt(userId, "jti-logout-001", expiresAt))
                contentType = MediaType.APPLICATION_JSON
                content = """{"refreshToken":"opaque-rt-1"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.loggedOut") { value(true) }
            }

        assertThat(logoutSlot.captured.userId).isEqualTo(UserId(userId))
        assertThat(logoutSlot.captured.accessTokenId).isEqualTo("jti-logout-001")
        assertThat(logoutSlot.captured.accessTokenExpiresAt).isEqualTo(expiresAt)
        assertThat(logoutSlot.captured.refreshToken).isEqualTo("opaque-rt-1")
    }

    @Test
    fun `login returns 200 OK on valid payload and 400 VALIDATION_FAILED on blank credentials`() {
        val userId = UserId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"))
        every { loginUseCase.login(LoginCommand("investor@spiko.fin", "StrongPassword123!")) } returns
            LoginResult(
                user =
                    User(
                        id = userId,
                        email = "investor@spiko.fin",
                        passwordHash = "hash",
                        fullName = "Ada Lovelace",
                        role = Role.INVESTOR,
                        status = UserStatus.ACTIVE,
                        createdAt = Instant.parse("2026-12-08T10:00:00Z"),
                    ),
                tokens =
                    AuthTokens(
                        accessToken = "jwt-login",
                        refreshToken = "opaque-login",
                        expiresInSeconds = 900,
                    ),
            )

        mockMvc
            .post("/api/v1/auth/login") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"investor@spiko.fin","password":"StrongPassword123!"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.tokens.accessToken") { value("jwt-login") }
            }

        mockMvc
            .post("/api/v1/auth/login") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"email":"bad-email","password":""}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `logout accepts omitted request body and rejects JWT missing jti claim`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val expiresAt = Instant.parse("2026-12-08T12:00:00Z")
        val logoutSlot = slot<LogoutCommand>()
        every { logoutUseCase.logout(capture(logoutSlot)) } just Runs

        mockMvc
            .post("/api/v1/auth/logout") {
                with(investorJwt(userId, "jti-bodyless", expiresAt))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.loggedOut") { value(true) }
            }

        assertThat(logoutSlot.captured.refreshToken).isNull()

        mockMvc
            .post("/api/v1/auth/logout") {
                with(
                    jwt()
                        .jwt { builder ->
                            builder
                                .subject(userId.toString())
                                .claim("roles", listOf("INVESTOR"))
                                .expiresAt(expiresAt)
                        }.authorities(SimpleGrantedAuthority("ROLE_INVESTOR")),
                )
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
    }

    private fun investorJwt(
        userId: UUID,
        jti: String,
        expiresAt: Instant,
    ) = jwt()
        .jwt { builder ->
            builder
                .subject(userId.toString())
                .jti(jti)
                .claim("roles", listOf("INVESTOR"))
                .expiresAt(expiresAt)
        }.authorities(SimpleGrantedAuthority("ROLE_INVESTOR"))
}

@TestConfiguration
class AuthControllerSliceConfig {
    @Bean
    fun registerUseCase(): RegisterUseCase = mockk()

    @Bean
    fun loginUseCase(): LoginUseCase = mockk()

    @Bean
    fun refreshTokenUseCase(): RefreshTokenUseCase = mockk()

    @Bean
    fun logoutUseCase(): LogoutUseCase = mockk()

    @Bean
    fun getCurrentUserUseCase(): GetCurrentUserUseCase = mockk()
}
