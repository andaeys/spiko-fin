package com.spiko.fin.shared.domain

/**
 * Structured field/reason pair included in ApiResponse error details.
 */
data class ErrorDetail(
    val field: String? = null,
    val reason: String,
)

/**
 * Exhaustive sealed hierarchy of domain exceptions.
 * Every domain failure maps deterministically to an ErrorCode, HTTP status, and retryable flag.
 */
sealed class DomainException(
    val errorCode: ErrorCode,
    override val message: String = errorCode.defaultMessage,
    val details: List<ErrorDetail> = emptyList(),
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class ValidationException(
    message: String = ErrorCode.VALIDATION_FAILED.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.VALIDATION_FAILED, message, details)

class MissingHeaderException(
    val headerName: String,
    message: String = "Required header '$headerName' is missing.",
) : DomainException(
        errorCode = ErrorCode.MISSING_REQUIRED_HEADER,
        message = message,
        details = listOf(ErrorDetail(field = headerName, reason = "Header is required")),
    )

class UnauthorizedException(
    message: String = ErrorCode.UNAUTHORIZED.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
    cause: Throwable? = null,
) : DomainException(ErrorCode.UNAUTHORIZED, message, details, cause)

class TokenReuseDetectedException(
    message: String = ErrorCode.TOKEN_REUSE_DETECTED.defaultMessage,
) : DomainException(ErrorCode.TOKEN_REUSE_DETECTED, message)

class ForbiddenException(
    message: String = ErrorCode.FORBIDDEN.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.FORBIDDEN, message, details)

class ResourceNotFoundException(
    message: String = ErrorCode.RESOURCE_NOT_FOUND.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.RESOURCE_NOT_FOUND, message, details)

class ResourceAlreadyExistsException(
    message: String = ErrorCode.RESOURCE_ALREADY_EXISTS.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
    cause: Throwable? = null,
) : DomainException(ErrorCode.RESOURCE_ALREADY_EXISTS, message, details, cause)

class ConcurrentModificationException(
    message: String = ErrorCode.CONCURRENT_MODIFICATION.defaultMessage,
    cause: Throwable? = null,
) : DomainException(ErrorCode.CONCURRENT_MODIFICATION, message, cause = cause)

class LockContentionException(
    message: String = ErrorCode.LOCK_CONTENTION.defaultMessage,
    cause: Throwable? = null,
) : DomainException(ErrorCode.LOCK_CONTENTION, message, cause = cause)

class InsufficientFundsException(
    message: String = ErrorCode.INSUFFICIENT_FUNDS.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.INSUFFICIENT_FUNDS, message, details)

class InsufficientHoldingsException(
    message: String = ErrorCode.INSUFFICIENT_HOLDINGS.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.INSUFFICIENT_HOLDINGS, message, details)

class ProductNotTradableException(
    message: String = ErrorCode.PRODUCT_NOT_TRADABLE.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.PRODUCT_NOT_TRADABLE, message, details)

class BelowMinimumAmountException(
    message: String = ErrorCode.BELOW_MINIMUM_AMOUNT.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.BELOW_MINIMUM_AMOUNT, message, details)

class AccountFrozenException(
    message: String = ErrorCode.ACCOUNT_FROZEN.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.ACCOUNT_FROZEN, message, details)

class IdempotencyKeyConflictException(
    message: String = ErrorCode.IDEMPOTENCY_KEY_CONFLICT.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT, message, details)

class CurrencyMismatchException(
    val expectedCurrency: String,
    val actualCurrency: String,
) : DomainException(
        errorCode = ErrorCode.CURRENCY_MISMATCH,
        message = "Currency mismatch: expected $expectedCurrency but received $actualCurrency.",
        details =
            listOf(
                ErrorDetail(
                    field = "currency",
                    reason = "Expected $expectedCurrency, got $actualCurrency",
                ),
            ),
    )

class InvalidAmountException(
    message: String = ErrorCode.INVALID_AMOUNT.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.INVALID_AMOUNT, message, details)

class RateLimitExceededException(
    val retryAfterSeconds: Long,
    message: String = ErrorCode.RATE_LIMIT_EXCEEDED.defaultMessage,
) : DomainException(ErrorCode.RATE_LIMIT_EXCEEDED, message)

class LedgerImbalanceException(
    message: String = ErrorCode.LEDGER_IMBALANCE.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.LEDGER_IMBALANCE, message, details)

class PayloadTooLargeException(
    message: String = ErrorCode.PAYLOAD_TOO_LARGE.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
) : DomainException(ErrorCode.PAYLOAD_TOO_LARGE, message, details)

class ServiceUnavailableException(
    message: String = ErrorCode.SERVICE_UNAVAILABLE.defaultMessage,
    details: List<ErrorDetail> = emptyList(),
    cause: Throwable? = null,
) : DomainException(ErrorCode.SERVICE_UNAVAILABLE, message, details, cause)
