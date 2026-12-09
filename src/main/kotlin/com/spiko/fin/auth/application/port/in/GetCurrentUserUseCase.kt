package com.spiko.fin.auth.application.port.`in`

import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.UserId

interface GetCurrentUserUseCase {
    fun getCurrentUser(userId: UserId): User
}
