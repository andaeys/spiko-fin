package com.spiko.fin.product.adapter.out.persistence

import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface InvestmentProductJpaRepository : JpaRepository<InvestmentProductJpaEntity, UUID> {
    fun existsByCode(code: String): Boolean

    fun findAllByIdIn(ids: Collection<UUID>): List<InvestmentProductJpaEntity>

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT p FROM InvestmentProductJpaEntity p WHERE p.id = :id")
    fun findByIdForShare(
        @Param("id") id: UUID,
    ): InvestmentProductJpaEntity?

    @Query(
        "SELECT p FROM InvestmentProductJpaEntity p " +
            "WHERE (:productType IS NULL OR p.productType = :productType) " +
            "AND (:status IS NULL OR p.status = :status) " +
            "ORDER BY p.code ASC",
    )
    fun findFiltered(
        @Param("productType") productType: ProductType?,
        @Param("status") status: ProductStatus?,
        pageable: Pageable,
    ): Page<InvestmentProductJpaEntity>
}
