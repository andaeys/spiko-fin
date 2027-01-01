package com.spiko.fin.unit.auth

import com.spiko.fin.account.application.port.`in`.CashAccountProvisioningPort
import com.spiko.fin.account.application.port.`in`.ProvisionedCashAccount
import com.spiko.fin.auth.application.port.`in`.LoginCommand
import com.spiko.fin.auth.application.port.`in`.LogoutCommand
import com.spiko.fin.auth.application.port.`in`.RefreshTokenCommand
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.out.RefreshTokenPort
import com.spiko.fin.auth.application.port.out.TokenDenylistPort
import com.spiko.fin.auth.application.port.out.UserRepositoryPort
import com.spiko.fin.auth.application.service.AuthService
import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ForbiddenException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.TokenReuseDetectedException
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Duration
import java.time.Instant
import java.util.UUID

@DisplayName("AuthService Unit Tests")
class AuthServiceTest {
    private val fixedInstant = Instant.parse("2026-12-08T10:00:00Z")
    private val harness = AuthTestFixtures.createJwtHarness(instant = fixedInstant)
    private val meterRegistry = SimpleMeterRegistry()
    private val fintechMetrics = FintechMetrics(meterRegistry)
    private val auditLogger = AuditLogger()
    private val userRepositoryPort = mockk<UserRepositoryPort>()
    private val refreshTokenPort = mockk<RefreshTokenPort>()
    private val tokenDenylistPort = mockk<TokenDenylistPort>()
    private val cashAccountProvisioningPort = mockk<CashAccountProvisioningPort>()
    private val passwordEncoder = mockk<PasswordEncoder>()

    private val jwtTokenProvider = harness.tokenProvider
    private val jwtDecoder = harness.jwtDecoder

    private val service =
        AuthService(
            userRepositoryPort = userRepositoryPort,
            refreshTokenPort = refreshTokenPort,
            tokenDenylistPort = tokenDenylistPort,
            cashAccountProvisioningPort = cashAccountProvisioningPort,
            jwtTokenProvider = jwtTokenProvider,
            passwordEncoder = passwordEncoder,
            clockProvider = harness.clockProvider,
            auditLogger = auditLogger,
            fintechMetrics = fintechMetrics,
        )

    @Test
    fun `register saves investor, provisions 0_0000 USD cash wallet, and persists hashed refresh token`() {
        val savedUserSlot = slot<User>()
        val savedRefreshSlot = slot<RefreshToken>()
        val provisionedAccountId = AccountId.generate()

        every { userRepositoryPort.existsByEmail("investor@spiko.fin") } returns false
        every { passwordEncoder.encode("StrongPass123!") } returns "\$argon2id\$encoded"
        every { userRepositoryPort.save(capture(savedUserSlot)) } answers { firstArg() }
        every { cashAccountProvisioningPort.provisionUserCashAccount(any(), "USD") } answers {
            ProvisionedCashAccount(
                accountId = provisionedAccountId,
                userId = UserId(firstArg()),
                currency = "USD",
                balance = Money.zero("USD"),
            )
        }
        every { refreshTokenPort.save(capture(savedRefreshSlot)) } answers { firstArg() }

        val result =
            service.register(
                RegisterCommand(
                    email = "  Investor@Spiko.FIN ",
                    password = "StrongPass123!",
                    fullName = "  Ada Lovelace  ",
                ),
            )

        assertThat(result.user.email).isEqualTo("investor@spiko.fin")
        assertThat(result.user.role).isEqualTo(Role.INVESTOR)
        assertThat(result.cashAccountId).isEqualTo(provisionedAccountId)
        assertThat(result.currency).isEqualTo("USD")
        assertThat(result.tokens.tokenType).isEqualTo("Bearer")
        assertThat(jwtDecoder.decode(result.tokens.accessToken).subject).isEqualTo(savedUserSlot.captured.id.toString())
        assertThat(savedRefreshSlot.captured.tokenHash).isEqualTo(
            jwtTokenProvider.hashRefreshToken(result.tokens.refreshToken),
        )
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_AUTH_EVENTS_TOTAL)
                .tag("action", "register")
                .tag("outcome", "success")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    @Test
    fun `register throws ResourceAlreadyExistsException when email already exists`() {
        every { userRepositoryPort.existsByEmail("dup@spiko.fin") } returns true

        assertThatThrownBy {
            service.register(RegisterCommand("DUP@spiko.fin", "StrongPass123!", "Ada Lovelace"))
        }.isInstanceOf(ResourceAlreadyExistsException::class.java)

        verify(exactly = 0) { userRepositoryPort.save(any()) }
        verify(exactly = 0) { cashAccountProvisioningPort.provisionUserCashAccount(any(), any()) }
    }

    @Test
    fun `login succeeds for active user and rejects unknown email, bad password, and inactive user with 401`() {
        val activeUser = sampleUser(status = UserStatus.ACTIVE)
        val suspendedUser = sampleUser(status = UserStatus.SUSPENDED)

        every { userRepositoryPort.findByEmail("investor@spiko.fin") } returns activeUser
        every { passwordEncoder.matches("RightPass123!", activeUser.passwordHash) } returns true
        every { refreshTokenPort.save(any()) } answers { firstArg() }

        val loginResult = service.login(LoginCommand("INVESTOR@spiko.fin", "RightPass123!"))
        assertThat(loginResult.user).isEqualTo(activeUser)
        assertThat(loginResult.tokens.accessToken).isNotBlank()

        every { userRepositoryPort.findByEmail("missing@spiko.fin") } returns null
        every { passwordEncoder.matches("WrongPass", any()) } returns false
        assertThatThrownBy { service.login(LoginCommand("missing@spiko.fin", "WrongPass")) }
            .isInstanceOf(UnauthorizedException::class.java)
            .hasMessage("Invalid email or password.")
        verify(exactly = 1) { passwordEncoder.matches("WrongPass", any()) }

        every { passwordEncoder.matches("WrongPass123!", activeUser.passwordHash) } returns false
        assertThatThrownBy { service.login(LoginCommand("investor@spiko.fin", "WrongPass123!")) }
            .isInstanceOf(UnauthorizedException::class.java)
            .hasMessage("Invalid email or password.")

        every { userRepositoryPort.findByEmail("suspended@spiko.fin") } returns suspendedUser
        every { passwordEncoder.matches("RightPass123!", suspendedUser.passwordHash) } returns true
        assertThatThrownBy { service.login(LoginCommand("suspended@spiko.fin", "RightPass123!")) }
            .isInstanceOf(UnauthorizedException::class.java)
            .hasMessage("Invalid email or password.")
    }

    @Test
    fun `refresh rotates valid token inside same family and rejects unknown, expired, or inactive user tokens`() {
        val user = sampleUser(status = UserStatus.ACTIVE)
        val familyId = UUID.randomUUID()
        val rawOldToken = "opaque-refresh-token-value"
        val oldHash = jwtTokenProvider.hashRefreshToken(rawOldToken)
        val stored =
            RefreshToken.issue(
                userId = user.id,
                tokenHash = oldHash,
                now = fixedInstant.minusSeconds(60),
                ttl = Duration.ofHours(1),
                tokenFamilyId = familyId,
            )

        val savedTokens = mutableListOf<RefreshToken>()
        every { refreshTokenPort.findByTokenHashForUpdate(oldHash) } returns stored
        every { userRepositoryPort.findById(user.id) } returns user
        every { refreshTokenPort.save(capture(savedTokens)) } answers { firstArg() }

        val result = service.refresh(RefreshTokenCommand(rawOldToken))

        assertThat(result.user).isEqualTo(user)
        assertThat(result.tokens.refreshToken).isNotEqualTo(rawOldToken)
        assertThat(savedTokens).hasSize(2)
        assertThat(savedTokens[0].id).isEqualTo(stored.id)
        assertThat(savedTokens[0].revoked).isTrue()
        assertThat(savedTokens[1].revoked).isFalse()
        assertThat(savedTokens[1].tokenFamilyId).isEqualTo(familyId)

        assertThatThrownBy { service.refresh(RefreshTokenCommand("   ")) }
            .isInstanceOf(UnauthorizedException::class.java)

        val unknownHash = jwtTokenProvider.hashRefreshToken("unknown")
        every { refreshTokenPort.findByTokenHashForUpdate(unknownHash) } returns null
        assertThatThrownBy { service.refresh(RefreshTokenCommand("unknown")) }
            .isInstanceOf(UnauthorizedException::class.java)

        val expiredHash = jwtTokenProvider.hashRefreshToken("expired")
        every { refreshTokenPort.findByTokenHashForUpdate(expiredHash) } returns
            stored.copy(tokenHash = expiredHash, expiresAt = fixedInstant)
        assertThatThrownBy { service.refresh(RefreshTokenCommand("expired")) }
            .isInstanceOf(UnauthorizedException::class.java)

        val inactiveUser = user.copy(status = UserStatus.LOCKED)
        every { userRepositoryPort.findById(user.id) } returns inactiveUser
        assertThatThrownBy { service.refresh(RefreshTokenCommand(rawOldToken)) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    @Test
    fun `refresh detects replayed revoked token, revokes entire family, and throws TokenReuseDetectedException`() {
        val user = sampleUser(status = UserStatus.ACTIVE)
        val familyId = UUID.randomUUID()
        val replayedRaw = "replayed-refresh-token"
        val replayedHash = jwtTokenProvider.hashRefreshToken(replayedRaw)
        val revokedToken =
            RefreshToken
                .issue(
                    userId = user.id,
                    tokenHash = replayedHash,
                    now = fixedInstant.minusSeconds(120),
                    ttl = Duration.ofDays(1),
                    tokenFamilyId = familyId,
                ).revoke()

        every { refreshTokenPort.findByTokenHashForUpdate(replayedHash) } returns revokedToken
        every { refreshTokenPort.revokeFamily(familyId) } returns 3

        assertThatThrownBy { service.refresh(RefreshTokenCommand(replayedRaw)) }
            .isInstanceOf(TokenReuseDetectedException::class.java)

        verify(exactly = 1) { refreshTokenPort.revokeFamily(familyId) }
        verify(exactly = 0) { refreshTokenPort.save(any()) }
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_AUTH_EVENTS_TOTAL)
                .tag("action", "token_reuse")
                .tag("outcome", "detected")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    @Test
    fun `logout revokes owned token family and denylists remaining JWT TTL`() {
        val ownerId = UserId.generate()
        val familyId = UUID.randomUUID()
        val ownedRaw = "owned-refresh-token"
        val ownedHash = jwtTokenProvider.hashRefreshToken(ownedRaw)
        val ownedRecord =
            RefreshToken.issue(
                userId = ownerId,
                tokenHash = ownedHash,
                now = fixedInstant,
                ttl = Duration.ofDays(1),
                tokenFamilyId = familyId,
            )

        every { refreshTokenPort.findByTokenHashForUpdate(ownedHash) } returns ownedRecord
        every { refreshTokenPort.revokeFamily(familyId) } returns 1
        every { tokenDenylistPort.denylist("jti-1", Duration.ofSeconds(330)) } just Runs

        service.logout(
            LogoutCommand(
                userId = ownerId,
                accessTokenId = "jti-1",
                accessTokenExpiresAt = fixedInstant.plusSeconds(300),
                refreshToken = ownedRaw,
            ),
        )
        verify(exactly = 1) { refreshTokenPort.revokeFamily(familyId) }
        verify(exactly = 1) { tokenDenylistPort.denylist("jti-1", Duration.ofSeconds(330)) }
    }

    @Test
    fun `logout includes clock skew buffer for tokens near or slightly past exp and skips beyond skew`() {
        val ownerId = UserId.generate()
        every { refreshTokenPort.revokeAllForUser(ownerId) } returns 1
        every { tokenDenylistPort.denylist(any(), any()) } just Runs

        // exp is 1s in the future -> 1s + 30s skew = 31s
        service.logout(
            LogoutCommand(
                userId = ownerId,
                accessTokenId = "jti-exp-minus-1",
                accessTokenExpiresAt = fixedInstant.plusSeconds(1),
                refreshToken = null,
            ),
        )
        // exp is 5s in the past (still inside 30s skew window) -> -5s + 30s skew = 25s
        service.logout(
            LogoutCommand(
                userId = ownerId,
                accessTokenId = "jti-exp-plus-5",
                accessTokenExpiresAt = fixedInstant.minusSeconds(5),
                refreshToken = null,
            ),
        )
        // exp is 31s in the past (beyond 30s skew window) -> -31s + 30s skew = -1s -> skipped
        service.logout(
            LogoutCommand(
                userId = ownerId,
                accessTokenId = "jti-exp-plus-31",
                accessTokenExpiresAt = fixedInstant.minusSeconds(31),
                refreshToken = null,
            ),
        )

        verify(exactly = 1) { tokenDenylistPort.denylist("jti-exp-minus-1", Duration.ofSeconds(31)) }
        verify(exactly = 1) { tokenDenylistPort.denylist("jti-exp-plus-5", Duration.ofSeconds(25)) }
        verify(exactly = 0) { tokenDenylistPort.denylist("jti-exp-plus-31", any()) }
    }

    @Test
    fun `logout enforces BOLA ownership, revokes all when token omitted, and skips expired JWT denylist`() {
        val ownerId = UserId.generate()
        val foreignUserId = UserId.generate()
        val ownedRaw = "owned-refresh-token"
        val ownedHash = jwtTokenProvider.hashRefreshToken(ownedRaw)
        val foreignRecord =
            RefreshToken.issue(
                userId = foreignUserId,
                tokenHash = ownedHash,
                now = fixedInstant,
                ttl = Duration.ofDays(1),
            )

        every { refreshTokenPort.findByTokenHashForUpdate(ownedHash) } returns foreignRecord
        assertThatThrownBy {
            service.logout(
                LogoutCommand(
                    userId = ownerId,
                    accessTokenId = "jti-2",
                    accessTokenExpiresAt = fixedInstant.plusSeconds(300),
                    refreshToken = ownedRaw,
                ),
            )
        }.isInstanceOf(ForbiddenException::class.java)

        every { refreshTokenPort.revokeAllForUser(ownerId) } returns 2
        service.logout(
            LogoutCommand(
                userId = ownerId,
                accessTokenId = "jti-expired",
                accessTokenExpiresAt = fixedInstant.minusSeconds(31),
                refreshToken = null,
            ),
        )
        verify(exactly = 1) { refreshTokenPort.revokeAllForUser(ownerId) }
        verify(exactly = 0) { tokenDenylistPort.denylist("jti-expired", any()) }
    }

    @Test
    fun `getCurrentUser returns active user and rejects missing or inactive accounts`() {
        val activeUser = sampleUser(status = UserStatus.ACTIVE)
        val lockedUser = activeUser.copy(status = UserStatus.LOCKED)

        every { userRepositoryPort.findById(activeUser.id) } returns activeUser
        assertThat(service.getCurrentUser(activeUser.id)).isEqualTo(activeUser)

        every { userRepositoryPort.findById(activeUser.id) } returns null
        assertThatThrownBy { service.getCurrentUser(activeUser.id) }
            .isInstanceOf(UnauthorizedException::class.java)

        every { userRepositoryPort.findById(activeUser.id) } returns lockedUser
        assertThatThrownBy { service.getCurrentUser(activeUser.id) }
            .isInstanceOf(UnauthorizedException::class.java)
    }

    private fun sampleUser(status: UserStatus): User =
        AuthTestFixtures.sampleUser(status = status, createdAt = fixedInstant)
}
