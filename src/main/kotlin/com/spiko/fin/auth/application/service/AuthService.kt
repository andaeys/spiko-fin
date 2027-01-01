package com.spiko.fin.auth.application.service

import com.spiko.fin.account.application.port.`in`.CashAccountProvisioningPort
import com.spiko.fin.auth.application.port.`in`.GetCurrentUserUseCase
import com.spiko.fin.auth.application.port.`in`.LoginCommand
import com.spiko.fin.auth.application.port.`in`.LoginResult
import com.spiko.fin.auth.application.port.`in`.LoginUseCase
import com.spiko.fin.auth.application.port.`in`.LogoutCommand
import com.spiko.fin.auth.application.port.`in`.LogoutUseCase
import com.spiko.fin.auth.application.port.`in`.RefreshTokenCommand
import com.spiko.fin.auth.application.port.`in`.RefreshTokenResult
import com.spiko.fin.auth.application.port.`in`.RefreshTokenUseCase
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.`in`.RegisterResult
import com.spiko.fin.auth.application.port.`in`.RegisterUseCase
import com.spiko.fin.auth.application.port.out.RefreshTokenPort
import com.spiko.fin.auth.application.port.out.TokenDenylistPort
import com.spiko.fin.auth.application.port.out.UserRepositoryPort
import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ForbiddenException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.TokenReuseDetectedException
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.observation.annotation.Observed
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.Locale
import java.util.UUID

/**
 * Core authentication and session lifecycle service enforcing Argon2id password verification,
 * atomic cash wallet provisioning on registration, RS256 access tokens, rotating refresh tokens
 * with family theft detection, and instant Redis JWT denylisting.
 */
@Service
class AuthService(
    private val userRepositoryPort: UserRepositoryPort,
    private val refreshTokenPort: RefreshTokenPort,
    private val tokenDenylistPort: TokenDenylistPort,
    private val cashAccountProvisioningPort: CashAccountProvisioningPort,
    private val jwtTokenProvider: JwtTokenProvider,
    private val passwordEncoder: PasswordEncoder,
    private val clockProvider: ClockProvider,
    private val auditLogger: AuditLogger,
    private val fintechMetrics: FintechMetrics,
) : RegisterUseCase,
    LoginUseCase,
    RefreshTokenUseCase,
    LogoutUseCase,
    GetCurrentUserUseCase {
    @Observed(name = "spiko.auth.register")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun register(command: RegisterCommand): RegisterResult {
        val normalizedEmail = User.normalizeEmail(command.email)
        val normalizedFullName = User.normalizeFullName(command.fullName)
        User.validateRawPassword(command.password)

        if (userRepositoryPort.existsByEmail(normalizedEmail)) {
            fintechMetrics.recordAuthEvent(ACTION_REGISTER, OUTCOME_FAILURE)
            auditLogger.logSecurityEvent(
                event = "USER_REGISTER_DUPLICATE",
                outcome = "REJECTED",
                details = mapOf("email" to normalizedEmail),
            )
            throw ResourceAlreadyExistsException("An account with this email already exists.")
        }

        val passwordHash =
            checkNotNull(passwordEncoder.encode(command.password)) {
                "PasswordEncoder returned null password hash."
            }
        val newUser =
            User.createInvestor(
                email = normalizedEmail,
                passwordHash = passwordHash,
                fullName = normalizedFullName,
                now = clockProvider.now(),
            )
        val savedUser = userRepositoryPort.save(newUser)
        val cashAccount =
            cashAccountProvisioningPort.provisionUserCashAccount(
                userId = savedUser.id,
                currency = Money.DEFAULT_CURRENCY,
            )
        val tokens = issueAndPersistTokens(savedUser)

        fintechMetrics.recordAuthEvent(ACTION_REGISTER, OUTCOME_SUCCESS)
        auditLogger.logSecurityEvent(
            event = "USER_REGISTERED",
            outcome = OUTCOME_SUCCESS,
            actorId = savedUser.id.toString(),
            details = mapOf("cashAccountId" to cashAccount.accountId.toString(), "currency" to cashAccount.currency),
        )

        return RegisterResult(
            user = savedUser,
            cashAccountId = cashAccount.accountId,
            currency = cashAccount.currency,
            tokens = tokens,
        )
    }

    @Observed(name = "spiko.auth.login")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun login(command: LoginCommand): LoginResult {
        val normalizedEmail = command.email.trim().lowercase(Locale.ROOT)
        val user = userRepositoryPort.findByEmail(normalizedEmail)
        if (user == null) {
            // Equalize Argon2id computation time for unknown emails to resist user enumeration timing attacks.
            passwordEncoder.matches(command.password, DUMMY_ARGON2_HASH)
            recordLoginFailure(actorId = null, reason = "USER_NOT_FOUND", email = normalizedEmail)
            throw UnauthorizedException(INVALID_CREDENTIALS_MESSAGE)
        }

        if (!passwordEncoder.matches(command.password, user.passwordHash)) {
            recordLoginFailure(actorId = user.id.toString(), reason = "BAD_PASSWORD", email = normalizedEmail)
            throw UnauthorizedException(INVALID_CREDENTIALS_MESSAGE)
        }

        if (!user.isActive()) {
            recordLoginFailure(actorId = user.id.toString(), reason = "ACCOUNT_INACTIVE", email = normalizedEmail)
            throw UnauthorizedException(INVALID_CREDENTIALS_MESSAGE)
        }

        val tokens = issueAndPersistTokens(user)
        fintechMetrics.recordAuthEvent(ACTION_LOGIN, OUTCOME_SUCCESS)
        auditLogger.logSecurityEvent(
            event = "USER_LOGIN_SUCCESS",
            outcome = OUTCOME_SUCCESS,
            actorId = user.id.toString(),
            details = mapOf("role" to user.role.name),
        )
        return LoginResult(user = user, tokens = tokens)
    }

    @Observed(name = "spiko.auth.refresh")
    @Transactional(
        isolation = Isolation.READ_COMMITTED,
        rollbackFor = [Throwable::class],
        noRollbackFor = [TokenReuseDetectedException::class],
    )
    override fun refresh(command: RefreshTokenCommand): RefreshTokenResult {
        val rawToken = command.refreshToken.trim()
        if (rawToken.isEmpty()) {
            fintechMetrics.recordAuthEvent(ACTION_REFRESH, OUTCOME_FAILURE)
            throw UnauthorizedException("Refresh token is invalid.")
        }

        val tokenHash = jwtTokenProvider.hashRefreshToken(rawToken)
        val storedToken =
            refreshTokenPort.findByTokenHashForUpdate(tokenHash)
                ?: run {
                    fintechMetrics.recordAuthEvent(ACTION_REFRESH, OUTCOME_FAILURE)
                    auditLogger.logSecurityEvent(event = "REFRESH_TOKEN_UNKNOWN", outcome = "REJECTED")
                    throw UnauthorizedException("Refresh token is invalid.")
                }

        if (storedToken.revoked) {
            handleTokenReuse(storedToken)
        }

        val now = clockProvider.now()
        if (storedToken.isExpired(now)) {
            fintechMetrics.recordAuthEvent(ACTION_REFRESH, OUTCOME_FAILURE)
            auditLogger.logSecurityEvent(
                event = "REFRESH_TOKEN_EXPIRED",
                outcome = "REJECTED",
                actorId = storedToken.userId.toString(),
                details = mapOf("familyId" to storedToken.tokenFamilyId.toString()),
            )
            throw UnauthorizedException("Refresh token has expired.")
        }

        val user = requireActiveUser(storedToken.userId)
        refreshTokenPort.save(storedToken.revoke())
        val rotatedTokens = issueAndPersistTokens(user = user, tokenFamilyId = storedToken.tokenFamilyId)

        fintechMetrics.recordAuthEvent(ACTION_REFRESH, OUTCOME_SUCCESS)
        return RefreshTokenResult(user = user, tokens = rotatedTokens)
    }

    @Observed(name = "spiko.auth.logout")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun logout(command: LogoutCommand) {
        revokeLogoutRefreshTokens(command)
        val denylistTtl =
            Duration
                .between(clockProvider.now(), command.accessTokenExpiresAt)
                .plus(jwtTokenProvider.clockSkew)
        if (!denylistTtl.isNegative && !denylistTtl.isZero) {
            tokenDenylistPort.denylist(command.accessTokenId, denylistTtl)
        }

        fintechMetrics.recordAuthEvent(ACTION_LOGOUT, OUTCOME_SUCCESS)
        auditLogger.logSecurityEvent(
            event = "USER_LOGOUT",
            outcome = OUTCOME_SUCCESS,
            actorId = command.userId.toString(),
            details = mapOf("jti" to command.accessTokenId),
        )
    }

    @Observed(name = "spiko.auth.me")
    @Transactional(readOnly = true)
    override fun getCurrentUser(userId: UserId): User = requireActiveUser(userId)

    private fun issueAndPersistTokens(
        user: User,
        tokenFamilyId: UUID? = null,
    ): AuthTokens {
        val accessToken = jwtTokenProvider.generateAccessToken(user)
        val refreshToken = jwtTokenProvider.generateRefreshToken()
        val now = clockProvider.now()
        val domainRefreshToken =
            if (tokenFamilyId != null) {
                RefreshToken.issue(
                    userId = user.id,
                    tokenHash = refreshToken.tokenHash,
                    now = now,
                    ttl = jwtTokenProvider.refreshTokenTtl,
                    tokenFamilyId = tokenFamilyId,
                )
            } else {
                RefreshToken.issue(
                    userId = user.id,
                    tokenHash = refreshToken.tokenHash,
                    now = now,
                    ttl = jwtTokenProvider.refreshTokenTtl,
                )
            }
        refreshTokenPort.save(domainRefreshToken)

        return AuthTokens(
            accessToken = accessToken.token,
            refreshToken = refreshToken.rawToken,
            expiresInSeconds = accessToken.expiresInSeconds,
        )
    }

    private fun handleTokenReuse(storedToken: RefreshToken): Nothing {
        val revokedCount = refreshTokenPort.revokeFamily(storedToken.tokenFamilyId)
        fintechMetrics.recordAuthEvent(ACTION_TOKEN_REUSE, OUTCOME_DETECTED)
        auditLogger.logSecurityEvent(
            event = "REFRESH_TOKEN_REUSE_DETECTED",
            outcome = "FAMILY_REVOKED",
            actorId = storedToken.userId.toString(),
            details =
                mapOf(
                    "familyId" to storedToken.tokenFamilyId.toString(),
                    "revokedCount" to revokedCount,
                ),
        )
        throw TokenReuseDetectedException()
    }

    private fun revokeLogoutRefreshTokens(command: LogoutCommand) {
        val rawRefreshToken = command.refreshToken?.trim()?.takeIf { it.isNotEmpty() }
        if (rawRefreshToken == null) {
            refreshTokenPort.revokeAllForUser(command.userId)
            return
        }

        val tokenHash = jwtTokenProvider.hashRefreshToken(rawRefreshToken)
        val stored = refreshTokenPort.findByTokenHashForUpdate(tokenHash) ?: return
        if (stored.userId != command.userId) {
            fintechMetrics.recordAuthEvent(ACTION_LOGOUT, OUTCOME_FAILURE)
            auditLogger.logSecurityEvent(
                event = "LOGOUT_TOKEN_OWNER_MISMATCH",
                outcome = "FORBIDDEN",
                actorId = command.userId.toString(),
                details = mapOf("familyId" to stored.tokenFamilyId.toString()),
            )
            throw ForbiddenException("You do not own the supplied refresh token.")
        }
        refreshTokenPort.revokeFamily(stored.tokenFamilyId)
    }

    private fun requireActiveUser(userId: UserId): User {
        val user = userRepositoryPort.findById(userId)
        if (user == null || !user.isActive()) {
            throw UnauthorizedException("User account is not active.")
        }
        return user
    }

    private fun recordLoginFailure(
        actorId: String?,
        reason: String,
        email: String,
    ) {
        fintechMetrics.recordAuthEvent(ACTION_LOGIN, OUTCOME_FAILURE)
        auditLogger.logSecurityEvent(
            event = "USER_LOGIN_FAILED",
            outcome = "REJECTED",
            actorId = actorId,
            details = mapOf("reason" to reason, "email" to email),
        )
    }

    companion object {
        private const val INVALID_CREDENTIALS_MESSAGE = "Invalid email or password."
        private const val ACTION_REGISTER = "register"
        private const val ACTION_LOGIN = "login"
        private const val ACTION_REFRESH = "refresh"
        private const val ACTION_LOGOUT = "logout"
        private const val ACTION_TOKEN_REUSE = "token_reuse"
        private const val OUTCOME_SUCCESS = "success"
        private const val OUTCOME_FAILURE = "failure"
        private const val OUTCOME_DETECTED = "detected"
        private const val DUMMY_ARGON2_HASH =
            "\$argon2id\$v=19\$m=16384,t=2,p=1\$AAAAAAAAAAAAAAAAAAAAAA" +
                "\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    }
}
