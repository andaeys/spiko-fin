package com.spiko.fin.shared.domain

/**
 * Exhaustive machine-readable fintech error code catalog.
 * Every error path across servlet filters, Spring Security, and MVC controllers maps to one of these codes.
 */
enum class ErrorCode(
    val httpStatus: Int,
    val defaultMessage: String,
    val retryable: Boolean,
) {
    VALIDATION_FAILED(
        httpStatus = 400,
        defaultMessage = "Request validation failed.",
        retryable = false,
    ),
    MISSING_REQUIRED_HEADER(
        httpStatus = 400,
        defaultMessage = "A required HTTP header is missing.",
        retryable = false,
    ),
    MALFORMED_REQUEST_BODY(
        httpStatus = 400,
        defaultMessage = "Request body is malformed or contains invalid values.",
        retryable = false,
    ),
    INVALID_PARAMETER(
        httpStatus = 400,
        defaultMessage = "One or more request parameters are invalid.",
        retryable = false,
    ),
    UNAUTHORIZED(
        httpStatus = 401,
        defaultMessage = "Authentication is required or credentials are invalid.",
        retryable = false,
    ),
    TOKEN_REUSE_DETECTED(
        httpStatus = 401,
        defaultMessage = "Refresh token reuse detected. Session has been revoked.",
        retryable = false,
    ),
    FORBIDDEN(
        httpStatus = 403,
        defaultMessage = "You do not have permission to perform this action.",
        retryable = false,
    ),
    RESOURCE_NOT_FOUND(
        httpStatus = 404,
        defaultMessage = "The requested resource was not found.",
        retryable = false,
    ),
    METHOD_NOT_ALLOWED(
        httpStatus = 405,
        defaultMessage = "HTTP method is not supported for this endpoint.",
        retryable = false,
    ),
    RESOURCE_ALREADY_EXISTS(
        httpStatus = 409,
        defaultMessage = "A conflicting resource already exists.",
        retryable = false,
    ),
    CONCURRENT_MODIFICATION(
        httpStatus = 409,
        defaultMessage = "The resource was modified concurrently. Please retry.",
        retryable = true,
    ),
    LOCK_CONTENTION(
        httpStatus = 409,
        defaultMessage = "The resource is currently busy. Please retry shortly.",
        retryable = true,
    ),
    INSUFFICIENT_FUNDS(
        httpStatus = 422,
        defaultMessage = "Available cash balance is insufficient for this transaction.",
        retryable = false,
    ),
    INSUFFICIENT_HOLDINGS(
        httpStatus = 422,
        defaultMessage = "Available investment holdings are insufficient for this order.",
        retryable = false,
    ),
    PRODUCT_NOT_TRADABLE(
        httpStatus = 422,
        defaultMessage = "The selected investment product is not currently tradable.",
        retryable = false,
    ),
    BELOW_MINIMUM_AMOUNT(
        httpStatus = 422,
        defaultMessage = "Order amount is below the product minimum investment threshold.",
        retryable = false,
    ),
    ACCOUNT_FROZEN(
        httpStatus = 422,
        defaultMessage = "Account is currently frozen and cannot process financial mutations.",
        retryable = false,
    ),
    IDEMPOTENCY_KEY_CONFLICT(
        httpStatus = 422,
        defaultMessage = "Idempotency-Key was already used with a different request payload.",
        retryable = false,
    ),
    CURRENCY_MISMATCH(
        httpStatus = 422,
        defaultMessage = "Monetary operation requires matching currencies.",
        retryable = false,
    ),
    INVALID_AMOUNT(
        httpStatus = 422,
        defaultMessage = "Financial amount or quantity violates domain constraints.",
        retryable = false,
    ),
    RATE_LIMIT_EXCEEDED(
        httpStatus = 429,
        defaultMessage = "Too many requests. Please wait before retrying.",
        retryable = true,
    ),
    PAYLOAD_TOO_LARGE(
        httpStatus = 413,
        defaultMessage = "Request payload exceeds the maximum allowed size.",
        retryable = false,
    ),
    LEDGER_IMBALANCE(
        httpStatus = 500,
        defaultMessage = "Accounting invariant violation detected.",
        retryable = false,
    ),
    INTERNAL_SERVER_ERROR(
        httpStatus = 500,
        defaultMessage = "An unexpected internal error occurred. Please retry later.",
        retryable = true,
    ),
    SERVICE_UNAVAILABLE(
        httpStatus = 503,
        defaultMessage = "Service is temporarily unavailable. Please retry shortly.",
        retryable = true,
    ),
}
