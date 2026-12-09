package com.spiko.fin.auth.application.port.out

import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.shared.domain.UserId
import java.util.UUID

interface RefreshTokenPort {
    fun save(refreshToken: RefreshToken): RefreshToken

    fun findByTokenHashForUpdate(tokenHash: String): RefreshToken?

    fun revokeFamily(tokenFamilyId: UUID): Int

    fun revokeAllForUser(userId: UserId): Int
}
