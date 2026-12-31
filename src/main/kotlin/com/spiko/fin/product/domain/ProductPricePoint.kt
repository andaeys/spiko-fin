package com.spiko.fin.product.domain

import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UuidV7
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Append-only historical NAV price snapshot for an investment product.
 */
data class ProductPricePoint(
    val id: UUID,
    val productId: ProductId,
    val navPrice: BigDecimal,
    val effectiveAt: Instant,
) {
    init {
        if (navPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "NAV price must be strictly positive.",
                details = listOf(ErrorDetail(field = FIELD_NAV_PRICE, reason = REASON_STRICTLY_POSITIVE)),
            )
        }
    }

    companion object {
        private const val FIELD_NAV_PRICE = "navPrice"
        private const val REASON_STRICTLY_POSITIVE = "NAV price must be strictly positive"

        fun create(
            productId: ProductId,
            navPrice: BigDecimal,
            effectiveAt: Instant,
        ): ProductPricePoint {
            val roundedNav = validateAndRoundNavPrice(navPrice)
            return ProductPricePoint(
                id = UuidV7.next(),
                productId = productId,
                navPrice = roundedNav,
                effectiveAt = effectiveAt,
            )
        }

        internal fun validateAndRoundNavPrice(rawNav: BigDecimal): BigDecimal {
            if (rawNav.compareTo(BigDecimal.ZERO) <= 0) {
                throw InvalidAmountException(
                    message = "NAV price must be strictly positive.",
                    details = listOf(ErrorDetail(field = FIELD_NAV_PRICE, reason = REASON_STRICTLY_POSITIVE)),
                )
            }
            val rounded = FinancialRounding.roundPrice(rawNav)
            if (rounded.compareTo(BigDecimal.ZERO) <= 0) {
                throw InvalidAmountException(
                    message = "NAV price must remain strictly positive after rounding to price scale.",
                    details = listOf(ErrorDetail(field = FIELD_NAV_PRICE, reason = REASON_STRICTLY_POSITIVE)),
                )
            }
            return rounded
        }
    }
}
