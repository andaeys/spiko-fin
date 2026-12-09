package com.spiko.fin.auth.adapter.out.persistence

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface RefreshTokenJpaRepository : JpaRepository<RefreshTokenJpaEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT rt FROM RefreshTokenJpaEntity rt WHERE rt.tokenHash = :tokenHash")
    fun findByTokenHashForUpdate(
        @Param("tokenHash") tokenHash: String,
    ): RefreshTokenJpaEntity?

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE RefreshTokenJpaEntity rt SET rt.revoked = true " +
            "WHERE rt.tokenFamilyId = :familyId AND rt.revoked = false",
    )
    fun revokeFamily(
        @Param("familyId") familyId: UUID,
    ): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        "UPDATE RefreshTokenJpaEntity rt SET rt.revoked = true " +
            "WHERE rt.userId = :userId AND rt.revoked = false",
    )
    fun revokeAllForUser(
        @Param("userId") userId: UUID,
    ): Int
}
