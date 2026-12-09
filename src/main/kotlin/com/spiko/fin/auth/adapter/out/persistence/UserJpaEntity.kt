package com.spiko.fin.auth.adapter.out.persistence

import com.spiko.fin.auth.domain.Role
import com.spiko.fin.auth.domain.User
import com.spiko.fin.auth.domain.UserStatus
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PersistableUuidEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * JPA entity mapped to the `users` table (Flyway V1).
 */
@Entity
@Table(name = "users")
class UserJpaEntity(
    id: UUID,
    @Column(name = "email", nullable = false, unique = true, length = 255)
    var email: String,
    @Column(name = "password_hash", nullable = false, length = 255)
    var passwordHash: String,
    @Column(name = "full_name", nullable = false, length = 255)
    var fullName: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 32)
    var role: Role,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    var status: UserStatus,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    isNewRecord: Boolean = true,
) : PersistableUuidEntity(id = id, isNewRecord = isNewRecord) {
    fun toDomain(): User =
        User(
            id = UserId(id),
            email = email,
            passwordHash = passwordHash,
            fullName = fullName,
            role = role,
            status = status,
            createdAt = createdAt,
        )

    companion object {
        fun fromDomain(
            user: User,
            isNew: Boolean = true,
        ): UserJpaEntity =
            UserJpaEntity(
                id = user.id.value,
                email = user.email,
                passwordHash = user.passwordHash,
                fullName = user.fullName,
                role = user.role,
                status = user.status,
                createdAt = user.createdAt,
                isNewRecord = isNew,
            )
    }
}
