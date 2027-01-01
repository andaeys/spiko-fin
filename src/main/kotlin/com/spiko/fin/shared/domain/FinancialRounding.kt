package com.spiko.fin.shared.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Extensible rounding policy contract (Open/Closed Principle).
 * All financial rounding across spiko-fin is routed exclusively through [FinancialRounding]
 * and enforced at build time by ArchUnit.
 */
interface RoundingPolicy {
    fun roundMoney(value: BigDecimal): BigDecimal

    fun calculateFee(
        grossAmount: BigDecimal,
        feeBps: Int,
    ): BigDecimal

    fun roundPrice(value: BigDecimal): BigDecimal

    fun calculateBuyUnits(
        grossAmount: BigDecimal,
        navPrice: BigDecimal,
    ): BigDecimal

    fun roundUnits(value: BigDecimal): BigDecimal

    fun calculatePercentage(
        numerator: BigDecimal,
        denominator: BigDecimal,
    ): BigDecimal

    fun divideIntermediate(
        numerator: BigDecimal,
        denominator: BigDecimal,
    ): BigDecimal
}

/**
 * Single authoritative financial rounding engine for spiko-fin:
 * - Monetary amounts: scale 4, HALF_EVEN (Banker's Rounding)
 * - Fees: scale 4, UP when feeBps > 0 and grossAmount > 0 (0.0000 when zero) to prevent micro-trade fee evasion
 * - NAV prices & unit quantities: scale 8, HALF_EVEN
 * - Buy unit allocation: scale 8, DOWN (truncate so investor never receives fractional dust exceeding paid cash)
 * - Percentages: scale 4, HALF_EVEN (returns 0.0000 when denominator is zero)
 * - Intermediate divisions: MathContext.DECIMAL128 (34-digit precision, HALF_EVEN)
 */
object FinancialRounding : RoundingPolicy {
    const val MONEY_SCALE = 4
    const val PRICE_SCALE = 8
    const val UNIT_SCALE = 8
    const val PERCENTAGE_SCALE = 4
    const val MIN_FEE_BPS = 0
    const val MAX_FEE_BPS = 10_000

    private val BPS_DIVISOR = BigDecimal("10000")
    private val PERCENT_MULTIPLIER = BigDecimal("100")
    private val INTERMEDIATE_CONTEXT: MathContext = MathContext.DECIMAL128
    private val ZERO_MONEY: BigDecimal = BigDecimal.ZERO.setScale(MONEY_SCALE, RoundingMode.HALF_EVEN)
    private val ZERO_PERCENT: BigDecimal = BigDecimal.ZERO.setScale(PERCENTAGE_SCALE, RoundingMode.HALF_EVEN)

    override fun roundMoney(value: BigDecimal): BigDecimal = value.setScale(MONEY_SCALE, RoundingMode.HALF_EVEN)

    override fun calculateFee(
        grossAmount: BigDecimal,
        feeBps: Int,
    ): BigDecimal {
        if (grossAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw InvalidAmountException(
                message = "Gross amount cannot be negative for fee calculation.",
                details = listOf(ErrorDetail(field = "grossAmount", reason = "Must be greater than or equal to zero")),
            )
        }
        if (feeBps !in MIN_FEE_BPS..MAX_FEE_BPS) {
            throw ValidationException(
                message = "Fee basis points must be between $MIN_FEE_BPS and $MAX_FEE_BPS.",
                details = listOf(ErrorDetail(field = "feeBps", reason = "Value $feeBps is outside valid range")),
            )
        }
        if (feeBps == 0 || grossAmount.compareTo(BigDecimal.ZERO) == 0) {
            return ZERO_MONEY
        }
        val rawFee =
            grossAmount
                .multiply(BigDecimal(feeBps), INTERMEDIATE_CONTEXT)
                .divide(BPS_DIVISOR, INTERMEDIATE_CONTEXT)
        return rawFee.setScale(MONEY_SCALE, RoundingMode.UP)
    }

    override fun roundPrice(value: BigDecimal): BigDecimal = value.setScale(PRICE_SCALE, RoundingMode.HALF_EVEN)

    override fun calculateBuyUnits(
        grossAmount: BigDecimal,
        navPrice: BigDecimal,
    ): BigDecimal {
        if (grossAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw InvalidAmountException(
                message = "Gross amount cannot be negative when calculating units.",
                details = listOf(ErrorDetail(field = "grossAmount", reason = "Must be greater than or equal to zero")),
            )
        }
        if (navPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "NAV price must be strictly positive.",
                details = listOf(ErrorDetail(field = "navPrice", reason = "Must be greater than zero")),
            )
        }
        val intermediate = divideIntermediate(grossAmount, navPrice)
        return intermediate.setScale(UNIT_SCALE, RoundingMode.DOWN)
    }

    override fun roundUnits(value: BigDecimal): BigDecimal = value.setScale(UNIT_SCALE, RoundingMode.HALF_EVEN)

    override fun calculatePercentage(
        numerator: BigDecimal,
        denominator: BigDecimal,
    ): BigDecimal {
        if (denominator.compareTo(BigDecimal.ZERO) == 0) {
            return ZERO_PERCENT
        }
        val ratio = divideIntermediate(numerator, denominator)
        return ratio
            .multiply(PERCENT_MULTIPLIER, INTERMEDIATE_CONTEXT)
            .setScale(PERCENTAGE_SCALE, RoundingMode.HALF_EVEN)
    }

    override fun divideIntermediate(
        numerator: BigDecimal,
        denominator: BigDecimal,
    ): BigDecimal {
        if (denominator.compareTo(BigDecimal.ZERO) == 0) {
            throw InvalidAmountException(
                message = "Division by zero is not permitted.",
                details = listOf(ErrorDetail(field = "denominator", reason = "Must not be zero")),
            )
        }
        return numerator.divide(denominator, INTERMEDIATE_CONTEXT)
    }
}
