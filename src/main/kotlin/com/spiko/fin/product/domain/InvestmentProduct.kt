package com.spiko.fin.product.domain

import com.spiko.fin.shared.domain.BelowMinimumAmountException
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.FinancialRounding
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.ProductNotTradableException
import com.spiko.fin.shared.domain.ValidationException
import java.math.BigDecimal
import java.time.Instant

/**
 * Result of creating a new investment product together with its initial NAV price snapshot.
 */
data class CreatedProduct(
    val product: InvestmentProduct,
    val initialPricePoint: ProductPricePoint,
)

/**
 * Result of updating a product's NAV together with the append-only price history entry.
 */
data class NavUpdateResult(
    val product: InvestmentProduct,
    val pricePoint: ProductPricePoint,
)

/**
 * Immutable investment product aggregate representing a tradable catalog offering.
 */
data class InvestmentProduct(
    val id: ProductId,
    val code: String,
    val name: String,
    val productType: ProductType,
    val currency: String,
    val currentNav: BigDecimal,
    val minInvestmentAmount: Money,
    val feeBps: Int,
    val status: ProductStatus,
    val version: Long,
    val updatedAt: Instant,
) {
    init {
        validateCode(code)
        validateName(name)
        val normalizedCurrency = Money.validateCurrency(currency)
        if (normalizedCurrency != minInvestmentAmount.currency) {
            throw CurrencyMismatchException(
                expectedCurrency = minInvestmentAmount.currency,
                actualCurrency = normalizedCurrency,
            )
        }
        if (currency != normalizedCurrency) {
            throw ValidationException(
                message = "Product currency '$currency' must be normalized uppercase ISO-4217.",
                details = listOf(ErrorDetail(field = "currency", reason = "Must be trimmed uppercase ISO-4217")),
            )
        }
        if (currentNav.compareTo(BigDecimal.ZERO) <= 0) {
            throw InvalidAmountException(
                message = "Current NAV must be strictly positive.",
                details = listOf(ErrorDetail(field = "currentNav", reason = "NAV price must be strictly positive")),
            )
        }
        minInvestmentAmount.requirePositive("minInvestmentAmount")
        if (feeBps !in FinancialRounding.MIN_FEE_BPS..FinancialRounding.MAX_FEE_BPS) {
            throw ValidationException(
                message =
                    "Fee basis points must be between " +
                        "${FinancialRounding.MIN_FEE_BPS} and ${FinancialRounding.MAX_FEE_BPS}.",
                details = listOf(ErrorDetail(field = "feeBps", reason = "Value $feeBps is outside valid range")),
            )
        }
        if (version < 0L) {
            throw ValidationException(
                message = "Product version must be non-negative.",
                details = listOf(ErrorDetail(field = "version", reason = "Must be greater than or equal to 0")),
            )
        }
    }

    fun updateNav(
        newNav: BigDecimal,
        now: Instant,
    ): NavUpdateResult {
        val roundedNav = ProductPricePoint.validateAndRoundNavPrice(newNav)
        val updatedProduct = copy(currentNav = roundedNav, updatedAt = now)
        val pricePoint = ProductPricePoint.create(productId = id, navPrice = roundedNav, effectiveAt = now)
        return NavUpdateResult(product = updatedProduct, pricePoint = pricePoint)
    }

    fun suspend(now: Instant): InvestmentProduct = transitionStatus(ProductStatus.SUSPENDED, now)

    fun activate(now: Instant): InvestmentProduct = transitionStatus(ProductStatus.ACTIVE, now)

    fun transitionStatus(
        targetStatus: ProductStatus,
        now: Instant,
    ): InvestmentProduct = copy(status = targetStatus, updatedAt = now)

    fun requireTradable() {
        if (status != ProductStatus.ACTIVE) {
            throw ProductNotTradableException(
                message = "Product '$code' is currently $status and cannot be traded.",
                details = listOf(ErrorDetail(field = "status", reason = "Product status is $status")),
            )
        }
    }

    fun requireMinimumInvestment(amount: Money) {
        minInvestmentAmount.requireSameCurrency(amount)
        if (amount < minInvestmentAmount) {
            throw BelowMinimumAmountException(
                message = "Investment amount $amount is below minimum $minInvestmentAmount for product '$code'.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "amount",
                            reason = "Must be at least $minInvestmentAmount",
                        ),
                    ),
            )
        }
    }

    private fun validateCode(value: String) {
        val normalized = value.trim().uppercase()
        val isValid =
            value == normalized &&
                value.length in MIN_CODE_LENGTH..MAX_CODE_LENGTH &&
                CODE_REGEX.matches(value)
        if (!isValid) {
            throw ValidationException(
                message = "Product code '$value' is invalid.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "code",
                            reason =
                                "Must be $MIN_CODE_LENGTH-$MAX_CODE_LENGTH uppercase alphanumeric characters, " +
                                    "underscores, or hyphens starting with an alphanumeric character",
                        ),
                    ),
            )
        }
    }

    private fun validateName(value: String) {
        val isValid = value == value.trim() && value.length in MIN_NAME_LENGTH..MAX_NAME_LENGTH
        if (!isValid) {
            throw ValidationException(
                message = "Product name must be trimmed and between $MIN_NAME_LENGTH and $MAX_NAME_LENGTH characters.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "name",
                            reason = "Must be trimmed and $MIN_NAME_LENGTH-$MAX_NAME_LENGTH characters long",
                        ),
                    ),
            )
        }
    }

    companion object {
        const val MIN_CODE_LENGTH = 2
        const val MAX_CODE_LENGTH = 64
        const val MIN_NAME_LENGTH = 2
        const val MAX_NAME_LENGTH = 255
        val CODE_REGEX: Regex = Regex("^[A-Z0-9][A-Z0-9_-]*$")

        @Suppress("LongParameterList")
        fun create(
            code: String,
            name: String,
            productType: ProductType,
            currency: String = Money.DEFAULT_CURRENCY,
            currentNav: BigDecimal,
            minInvestmentAmount: BigDecimal,
            feeBps: Int,
            now: Instant,
        ): CreatedProduct {
            val normalizedCode = code.trim().uppercase()
            val normalizedName = name.trim()
            val normalizedCurrency = Money.validateCurrency(currency)
            val roundedNav = ProductPricePoint.validateAndRoundNavPrice(currentNav)
            val minMoney = Money.of(minInvestmentAmount, normalizedCurrency).requirePositive("minInvestmentAmount")
            val productId = ProductId.generate()

            val product =
                InvestmentProduct(
                    id = productId,
                    code = normalizedCode,
                    name = normalizedName,
                    productType = productType,
                    currency = normalizedCurrency,
                    currentNav = roundedNav,
                    minInvestmentAmount = minMoney,
                    feeBps = feeBps,
                    status = ProductStatus.ACTIVE,
                    version = 0L,
                    updatedAt = now,
                )
            val initialPricePoint =
                ProductPricePoint.create(
                    productId = productId,
                    navPrice = roundedNav,
                    effectiveAt = now,
                )
            return CreatedProduct(product = product, initialPricePoint = initialPricePoint)
        }
    }
}
