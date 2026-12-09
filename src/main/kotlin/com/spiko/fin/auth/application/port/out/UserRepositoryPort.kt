package com.spiko.fin.auth.application.port.out

import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.UserId

interface UserRepositoryPort {
    fun existsByEmail(email: String): Boolean

    fun findByEmail(email: String): User?

    fun findById(id: UserId): User?

    fun save(user: User): User
}
