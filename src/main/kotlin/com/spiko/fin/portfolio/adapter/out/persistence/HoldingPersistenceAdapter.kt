package com.spiko.fin.portfolio.adapter.out.persistence

import com.spiko.fin.portfolio.application.port.out.HoldingRepositoryPort
import com.spiko.fin.portfolio.domain.PortfolioHolding
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.Quantity
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.persistence.PostgresLockTimeout
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * JPA outbound persistence adapter for portfolio holdings with race-safe first-buy initialization
 * and transaction-scoped pessimistic row locking.
 */
@Component
class HoldingPersistenceAdapter(
    private val portfolioHoldingJpaRepository: PortfolioHoldingJpaRepository,
) : HoldingRepositoryPort {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    override fun findAllByUserId(userId: UserId): List<PortfolioHolding> =
        portfolioHoldingJpaRepository.findAllByUserId(userId.value).map { it.toDomain() }

    override fun findByUserIdAndProductId(
        userId: UserId,
        productId: ProductId,
    ): PortfolioHolding? =
        portfolioHoldingJpaRepository.findByUserIdAndProductId(userId.value, productId.value)?.toDomain()

    override fun findUnitsByUserIdAndProductId(
        userId: UserId,
        productId: ProductId,
    ): Quantity? =
        portfolioHoldingJpaRepository
            .findUnitsByUserIdAndProductId(userId.value, productId.value)
            ?.let(Quantity::of)

    override fun ensureRowExistsAndLock(
        userId: UserId,
        productId: ProductId,
        currency: String,
        now: Instant,
    ): PortfolioHolding {
        PostgresLockTimeout.apply(entityManager)
        portfolioHoldingJpaRepository.insertEmptyIfAbsent(
            id = UuidV7.next(),
            userId = userId.value,
            productId = productId.value,
            currency = currency,
            updatedAt = now,
        )
        val entity =
            checkNotNull(
                portfolioHoldingJpaRepository.findByUserIdAndProductIdForUpdate(userId.value, productId.value),
            ) {
                "Portfolio holding row was not found after INSERT ON CONFLICT DO NOTHING " +
                    "for userId='$userId', productId='$productId'."
            }
        return entity.toDomain()
    }

    override fun findByUserIdAndProductIdForUpdate(
        userId: UserId,
        productId: ProductId,
        currency: String,
    ): PortfolioHolding? {
        PostgresLockTimeout.apply(entityManager)
        return portfolioHoldingJpaRepository
            .findByUserIdAndProductIdForUpdate(userId.value, productId.value)
            ?.toDomain()
    }

    override fun save(holding: PortfolioHolding): PortfolioHolding =
        portfolioHoldingJpaRepository
            .save(PortfolioHoldingJpaEntity.fromDomain(holding, isNew = false))
            .toDomain()
}
