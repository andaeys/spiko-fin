package com.spiko.fin.unit.auth

import com.spiko.fin.auth.application.service.JwtTokenProvider
import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.config.JwtKeyConfig
import com.spiko.fin.shared.config.JwtProperties
import com.spiko.fin.shared.config.RsaKeyMaterial
import com.spiko.fin.shared.config.TokenDenylistLookup
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.UserId
import org.springframework.security.oauth2.jwt.JwtDecoder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

data class JwtTestHarness(
    val clockProvider: ClockProvider,
    val keyMaterial: RsaKeyMaterial,
    val tokenProvider: JwtTokenProvider,
    val jwtDecoder: JwtDecoder,
)

object AuthTestFixtures {
    fun fixedClockProvider(instant: Instant): ClockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(instant, ZoneOffset.UTC)
        }

    fun createJwtHarness(
        instant: Instant,
        issuer: String = "spiko-fin-test",
        accessTokenTtl: Duration = Duration.ofMinutes(15),
        refreshTokenTtl: Duration = Duration.ofDays(7),
    ): JwtTestHarness {
        val clockProvider = fixedClockProvider(instant)
        val properties =
            JwtProperties(
                issuer = issuer,
                accessTokenTtl = accessTokenTtl,
                refreshTokenTtl = refreshTokenTtl,
                allowEphemeralKeyGeneration = true,
            )
        val keyConfig = JwtKeyConfig()
        val keyMaterial = keyConfig.buildRsaKeyMaterial(properties)
        val encoder = keyConfig.jwtEncoder(keyMaterial)
        val decoder =
            keyConfig.jwtDecoder(
                keyMaterial = keyMaterial,
                jwtProperties = properties,
                clockProvider = clockProvider,
                tokenDenylistLookup = TokenDenylistLookup { false },
            )
        val provider =
            JwtTokenProvider(
                jwtEncoder = encoder,
                keyMaterial = keyMaterial,
                jwtProperties = properties,
                clockProvider = clockProvider,
            )
        return JwtTestHarness(
            clockProvider = clockProvider,
            keyMaterial = keyMaterial,
            tokenProvider = provider,
            jwtDecoder = decoder,
        )
    }

    fun sampleUser(
        id: UserId = UserId.generate(),
        role: Role = Role.INVESTOR,
        status: UserStatus = UserStatus.ACTIVE,
        createdAt: Instant = Instant.parse("2026-12-08T10:00:00Z"),
    ): User =
        User(
            id = id,
            email = "investor@spiko.fin",
            passwordHash = "\$argon2id\$v=19\$m=16384,t=2,p=1\$salt\$hash",
            fullName = "Ada Lovelace",
            role = role,
            status = status,
            createdAt = createdAt,
        )
}
