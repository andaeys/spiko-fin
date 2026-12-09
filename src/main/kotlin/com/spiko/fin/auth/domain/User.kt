package com.spiko.fin.auth.domain

import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import java.time.Instant
import java.util.Locale

/**
 * Core identity aggregate in the `auth` domain.
 */
data class User(
    val id: UserId,
    val email: String,
    val passwordHash: String,
    val fullName: String,
    val role: Role,
    val status: UserStatus,
    val createdAt: Instant,
) {
    fun isActive(): Boolean = status == UserStatus.ACTIVE

    override fun toString(): String =
        "User(id=$id, email='[REDACTED]', passwordHash='[REDACTED]', " +
            "fullName='[REDACTED]', role=$role, status=$status, createdAt=$createdAt)"

    companion object {
        const val MIN_PASSWORD_LENGTH = 8
        const val MAX_PASSWORD_LENGTH = 128
        const val MIN_FULL_NAME_LENGTH = 2
        const val MAX_FULL_NAME_LENGTH = 255
        const val MAX_EMAIL_LENGTH = 255
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

        fun normalizeEmail(rawEmail: String): String {
            val normalized = rawEmail.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty() || normalized.length > MAX_EMAIL_LENGTH || !EMAIL_REGEX.matches(normalized)) {
                throw ValidationException(
                    message = "Email address is invalid.",
                    details = listOf(ErrorDetail(field = "email", reason = "Must be a valid email address")),
                )
            }
            return normalized
        }

        fun normalizeFullName(rawFullName: String): String {
            val normalized = rawFullName.trim()
            if (normalized.length !in MIN_FULL_NAME_LENGTH..MAX_FULL_NAME_LENGTH) {
                throw ValidationException(
                    message = "Full name length must be between $MIN_FULL_NAME_LENGTH and $MAX_FULL_NAME_LENGTH.",
                    details =
                        listOf(
                            ErrorDetail(
                                field = "fullName",
                                reason = "Length must be between $MIN_FULL_NAME_LENGTH and $MAX_FULL_NAME_LENGTH",
                            ),
                        ),
                )
            }
            return normalized
        }

        fun validateRawPassword(rawPassword: String) {
            if (rawPassword.isBlank() || rawPassword.length !in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) {
                throw ValidationException(
                    message = "Password length must be between $MIN_PASSWORD_LENGTH and $MAX_PASSWORD_LENGTH.",
                    details =
                        listOf(
                            ErrorDetail(
                                field = "password",
                                reason = "Length must be between $MIN_PASSWORD_LENGTH and $MAX_PASSWORD_LENGTH",
                            ),
                        ),
                )
            }
        }

        fun createInvestor(
            email: String,
            passwordHash: String,
            fullName: String,
            now: Instant,
        ): User {
            require(passwordHash.isNotBlank()) { "Password hash must not be blank." }
            return User(
                id = UserId.generate(),
                email = normalizeEmail(email),
                passwordHash = passwordHash,
                fullName = normalizeFullName(fullName),
                role = Role.INVESTOR,
                status = UserStatus.ACTIVE,
                createdAt = now,
            )
        }
    }
}
