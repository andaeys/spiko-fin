package com.spiko.fin.auth.adapter.out.persistence

import com.spiko.fin.auth.application.port.out.RefreshTokenPort
import com.spiko.fin.auth.domain.RefreshToken
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.PostgresLockTimeout
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class RefreshTokenPersistenceAdapter(
    private val refreshTokenJpaRepository: RefreshTokenJpaRepository,
) : RefreshTokenPort {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    override fun save(refreshToken: RefreshToken): RefreshToken =
        refreshTokenJpaRepository.save(RefreshTokenJpaEntity.fromDomain(refreshToken)).toDomain()

    override fun findByTokenHashForUpdate(tokenHash: String): RefreshToken? {
        PostgresLockTimeout.apply(entityManager)
        return refreshTokenJpaRepository.findByTokenHashForUpdate(tokenHash)?.toDomain()
    }

    override fun revokeFamily(tokenFamilyId: UUID): Int = refreshTokenJpaRepository.revokeFamily(tokenFamilyId)

    override fun revokeAllForUser(userId: UserId): Int = refreshTokenJpaRepository.revokeAllForUser(userId.value)
}
