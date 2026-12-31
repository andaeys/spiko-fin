package com.spiko.fin.product.application.port.`in`

import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductStatus
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId
import java.math.BigDecimal

/**
 * Administrative command to create a new investment product and its initial NAV price point.
 */
data class CreateProductCommand(
    val actorId: UserId,
    val code: String,
    val name: String,
    val productType: ProductType,
    val currency: String = Money.DEFAULT_CURRENCY,
    val currentNav: BigDecimal,
    val minInvestmentAmount: BigDecimal,
    val feeBps: Int,
    val idempotencyKey: String? = null,
)

/**
 * Result of executing [ManageProductUseCase.createProduct].
 */
data class CreateProductResult(
    val product: InvestmentProduct,
    val replayed: Boolean,
)

/**
 * Administrative command to update a product's NAV using optimistic locking.
 */
data class UpdateProductNavCommand(
    val actorId: UserId,
    val productId: ProductId,
    val navPrice: BigDecimal,
    val expectedVersion: Long,
)

/**
 * Administrative command to transition a product's status using optimistic locking.
 */
data class UpdateProductStatusCommand(
    val actorId: UserId,
    val productId: ProductId,
    val status: ProductStatus,
    val expectedVersion: Long,
)

/**
 * Inbound port for administrative product catalog lifecycle mutations.
 */
interface ManageProductUseCase {
    fun createProduct(command: CreateProductCommand): CreateProductResult

    fun updateNavPrice(command: UpdateProductNavCommand): InvestmentProduct

    fun updateStatus(command: UpdateProductStatusCommand): InvestmentProduct
}
