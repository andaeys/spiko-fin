package com.spiko.fin.auth.application.port.`in`

import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.User

data class LoginCommand(
    val email: String,
    val password: String,
) {
    override fun toString(): String = "LoginCommand(email='[REDACTED]', password='[REDACTED]')"
}

data class LoginResult(
    val user: User,
    val tokens: AuthTokens,
)

interface LoginUseCase {
    fun login(command: LoginCommand): LoginResult
}
