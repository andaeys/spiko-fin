package com.spiko.fin.auth.application.port.`in`

import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.User

data class RefreshTokenCommand(
    val refreshToken: String,
) {
    override fun toString(): String = "RefreshTokenCommand(refreshToken='[REDACTED]')"
}

data class RefreshTokenResult(
    val user: User,
    val tokens: AuthTokens,
)

interface RefreshTokenUseCase {
    fun refresh(command: RefreshTokenCommand): RefreshTokenResult
}
