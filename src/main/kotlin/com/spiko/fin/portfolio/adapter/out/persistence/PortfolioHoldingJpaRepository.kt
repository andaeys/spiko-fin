package com.spiko.fin.portfolio.adapter.out.persistence

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

interface PortfolioHoldingJpaRepository : JpaRepository<PortfolioHoldingJpaEntity, UUID> {
    fun findAllByUserId(userId: UUID): List<PortfolioHoldingJpaEntity>

    fun findByUserIdAndProductId(
        userId: UUID,
        productId: UUID,
    ): PortfolioHoldingJpaEntity?

    // Scalar projection avoids loading an unlocked entity into Hibernate's L1 cache before FOR UPDATE locking.
    @Query("SELECT h.units FROM PortfolioHoldingJpaEntity h WHERE h.userId = :userId AND h.productId = :productId")
    fun findUnitsByUserIdAndProductId(
        @Param("userId") userId: UUID,
        @Param("productId") productId: UUID,
    ): BigDecimal?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM PortfolioHoldingJpaEntity h WHERE h.userId = :userId AND h.productId = :productId")
    fun findByUserIdAndProductIdForUpdate(
        @Param("userId") userId: UUID,
        @Param("productId") productId: UUID,
    ): PortfolioHoldingJpaEntity?

    @Modifying
    @Query(
        value =
            """
            INSERT INTO portfolio_holdings (
                id, user_id, product_id, currency, units, avg_cost_basis,
                total_cost_basis, realized_pnl, version, updated_at
            )
            VALUES (:id, :userId, :productId, :currency, 0, 0, 0, 0, 0, :updatedAt)
            ON CONFLICT (user_id, product_id) DO NOTHING
            """,
        nativeQuery = true,
    )
    fun insertEmptyIfAbsent(
        @Param("id") id: UUID,
        @Param("userId") userId: UUID,
        @Param("productId") productId: UUID,
        @Param("currency") currency: String,
        @Param("updatedAt") updatedAt: Instant,
    ): Int
}
