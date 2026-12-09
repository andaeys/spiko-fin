package com.spiko.fin.auth.application.port.`in`

import com.spiko.fin.auth.domain.AuthTokens
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.AccountId

data class RegisterCommand(
    val email: String,
    val password: String,
    val fullName: String,
) {
    override fun toString(): String =
        "RegisterCommand(email='[REDACTED]', password='[REDACTED]', fullName='[REDACTED]')"
}

data class RegisterResult(
    val user: User,
    val cashAccountId: AccountId,
    val currency: String,
    val tokens: AuthTokens,
)

interface RegisterUseCase {
    fun register(command: RegisterCommand): RegisterResult
}
