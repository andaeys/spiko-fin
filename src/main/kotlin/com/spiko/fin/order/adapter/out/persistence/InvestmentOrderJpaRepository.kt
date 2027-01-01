package com.spiko.fin.order.adapter.out.persistence

import com.spiko.fin.order.domain.OrderSide
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface InvestmentOrderJpaRepository : JpaRepository<InvestmentOrderJpaEntity, UUID> {
    fun findByIdAndUserId(
        id: UUID,
        userId: UUID,
    ): InvestmentOrderJpaEntity?

    @Query(
        """
        SELECT o FROM InvestmentOrderJpaEntity o
        WHERE o.userId = :userId
          AND (:side IS NULL OR o.side = :side)
          AND (:productId IS NULL OR o.productId = :productId)
        ORDER BY o.createdAt DESC, o.id DESC
        """,
    )
    fun findFiltered(
        @Param("userId") userId: UUID,
        @Param("side") side: OrderSide?,
        @Param("productId") productId: UUID?,
        pageable: Pageable,
    ): Page<InvestmentOrderJpaEntity>
}
