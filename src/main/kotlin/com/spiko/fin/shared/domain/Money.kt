package com.spiko.fin.shared.domain

import java.math.BigDecimal

/**
 * Immutable monetary value object with explicit 3-letter ISO-4217 currency (default: USD).
 * Scale is always normalized to 4 decimal places via [FinancialRounding.roundMoney].
 */
class Money private constructor(
    val amount: BigDecimal,
    val currency: String,
) : Comparable<Money> {
    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        return of(amount.add(other.amount), currency)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        return of(amount.subtract(other.amount), currency)
    }

    operator fun times(multiplier: BigDecimal): Money = of(amount.multiply(multiplier), currency)

    fun isPositive(): Boolean = amount.compareTo(BigDecimal.ZERO) > 0

    fun isZero(): Boolean = amount.compareTo(BigDecimal.ZERO) == 0

    fun isNegative(): Boolean = amount.compareTo(BigDecimal.ZERO) < 0

    fun requirePositive(field: String = "amount"): Money {
        if (!isPositive()) {
            throw InvalidAmountException(
                message = "Monetary amount must be strictly positive.",
                details = listOf(ErrorDetail(field = field, reason = "Must be greater than zero")),
            )
        }
        return this
    }

    fun requireNonNegative(field: String = "amount"): Money {
        if (isNegative()) {
            throw InvalidAmountException(
                message = "Monetary amount cannot be negative.",
                details = listOf(ErrorDetail(field = field, reason = "Must be greater than or equal to zero")),
            )
        }
        return this
    }

    fun requireSameCurrency(other: Money) {
        if (currency != other.currency) {
            throw CurrencyMismatchException(expectedCurrency = currency, actualCurrency = other.currency)
        }
    }

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return amount.compareTo(other.amount)
    }

    fun toPlainString(): String = amount.toPlainString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Money) return false
        return currency == other.currency && amount.compareTo(other.amount) == 0
    }

    override fun hashCode(): Int {
        var result = amount.stripTrailingZeros().hashCode()
        result = HASH_MULTIPLIER * result + currency.hashCode()
        return result
    }

    override fun toString(): String = "${amount.toPlainString()} $currency"

    companion object {
        const val DEFAULT_CURRENCY: String = "USD"
        private const val HASH_MULTIPLIER: Int = 31
        private val ISO_CURRENCY_REGEX = Regex("^[A-Z]{3}$")

        fun of(
            amount: BigDecimal,
            currency: String = DEFAULT_CURRENCY,
        ): Money {
            val normalizedCurrency = validateCurrency(currency)
            return Money(FinancialRounding.roundMoney(amount), normalizedCurrency)
        }

        fun of(
            amount: String,
            currency: String = DEFAULT_CURRENCY,
        ): Money {
            val parsed =
                try {
                    BigDecimal(amount.trim())
                } catch (ex: NumberFormatException) {
                    throw InvalidAmountException(
                        message = "Invalid monetary amount format: '$amount'.",
                        details = listOf(ErrorDetail(field = "amount", reason = ex.message ?: "Not a valid decimal")),
                    )
                }
            return of(parsed, currency)
        }

        fun zero(currency: String = DEFAULT_CURRENCY): Money = of(BigDecimal.ZERO, currency)

        fun validateCurrency(currency: String): String {
            val normalized = currency.trim().uppercase()
            if (!ISO_CURRENCY_REGEX.matches(normalized)) {
                throw ValidationException(
                    message = "Invalid ISO-4217 currency code: '$currency'.",
                    details = listOf(ErrorDetail(field = "currency", reason = "Must be a 3-letter uppercase code")),
                )
            }
            return normalized
        }
    }
}
