package com.spiko.fin.auth.application.port.`in`

import com.spiko.fin.shared.domain.UserId
import java.time.Instant

data class LogoutCommand(
    val userId: UserId,
    val accessTokenId: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String? = null,
) {
    override fun toString(): String =
        "LogoutCommand(userId=$userId, accessTokenId='$accessTokenId', " +
            "accessTokenExpiresAt=$accessTokenExpiresAt, refreshToken='[REDACTED]')"
}

interface LogoutUseCase {
    fun logout(command: LogoutCommand)
}
