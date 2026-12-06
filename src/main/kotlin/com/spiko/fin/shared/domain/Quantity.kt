package com.spiko.fin.shared.domain

import java.math.BigDecimal

/**
 * Immutable investment unit/share quantity value object supporting fractional holdings.
 * Scale is always normalized to 8 decimal places via [FinancialRounding.roundUnits].
 */
class Quantity private constructor(
    val units: BigDecimal,
) : Comparable<Quantity> {
    operator fun plus(other: Quantity): Quantity = of(units.add(other.units))

    operator fun minus(other: Quantity): Quantity = of(units.subtract(other.units))

    fun isPositive(): Boolean = units.compareTo(BigDecimal.ZERO) > 0

    fun isZero(): Boolean = units.compareTo(BigDecimal.ZERO) == 0

    fun isNegative(): Boolean = units.compareTo(BigDecimal.ZERO) < 0

    fun requirePositive(field: String = "units"): Quantity {
        if (!isPositive()) {
            throw InvalidAmountException(
                message = "Quantity must be strictly positive.",
                details = listOf(ErrorDetail(field = field, reason = "Must be greater than zero")),
            )
        }
        return this
    }

    fun requireNonNegative(field: String = "units"): Quantity {
        if (isNegative()) {
            throw InvalidAmountException(
                message = "Quantity cannot be negative.",
                details = listOf(ErrorDetail(field = field, reason = "Must be greater than or equal to zero")),
            )
        }
        return this
    }

    override fun compareTo(other: Quantity): Int = units.compareTo(other.units)

    fun toPlainString(): String = units.toPlainString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Quantity) return false
        return units.compareTo(other.units) == 0
    }

    override fun hashCode(): Int = units.stripTrailingZeros().hashCode()

    override fun toString(): String = units.toPlainString()

    companion object {
        fun of(units: BigDecimal): Quantity = Quantity(FinancialRounding.roundUnits(units))

        fun of(units: String): Quantity {
            val parsed =
                try {
                    BigDecimal(units.trim())
                } catch (ex: NumberFormatException) {
                    throw InvalidAmountException(
                        message = "Invalid quantity format: '$units'.",
                        details = listOf(ErrorDetail(field = "units", reason = ex.message ?: "Not a valid decimal")),
                    )
                }
            return of(parsed)
        }

        fun fromBuyAllocation(
            grossAmount: BigDecimal,
            navPrice: BigDecimal,
        ): Quantity = Quantity(FinancialRounding.calculateBuyUnits(grossAmount, navPrice))

        fun zero(): Quantity = of(BigDecimal.ZERO)
    }
}
