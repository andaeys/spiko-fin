package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.BelowMinimumAmountException
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.DomainException
import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.ForbiddenException
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InsufficientHoldingsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerImbalanceException
import com.spiko.fin.shared.domain.LockContentionException
import com.spiko.fin.shared.domain.MissingHeaderException
import com.spiko.fin.shared.domain.PayloadTooLargeException
import com.spiko.fin.shared.domain.ProductNotTradableException
import com.spiko.fin.shared.domain.RateLimitExceededException
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.ServiceUnavailableException
import com.spiko.fin.shared.domain.TokenReuseDetectedException
import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("DomainException & ErrorCode Catalog Unit Tests")
class DomainExceptionTest {
    @Test
    fun `every DomainException maps deterministically to expected ErrorCode, HTTP status, and retryable flag`() {
        val cases: List<Pair<DomainException, Triple<ErrorCode, Int, Boolean>>> =
            listOf(
                ValidationException() to Triple(ErrorCode.VALIDATION_FAILED, 400, false),
                MissingHeaderException("Idempotency-Key") to Triple(ErrorCode.MISSING_REQUIRED_HEADER, 400, false),
                UnauthorizedException() to Triple(ErrorCode.UNAUTHORIZED, 401, false),
                TokenReuseDetectedException() to Triple(ErrorCode.TOKEN_REUSE_DETECTED, 401, false),
                ForbiddenException() to Triple(ErrorCode.FORBIDDEN, 403, false),
                ResourceNotFoundException() to Triple(ErrorCode.RESOURCE_NOT_FOUND, 404, false),
                ResourceAlreadyExistsException() to Triple(ErrorCode.RESOURCE_ALREADY_EXISTS, 409, false),
                ConcurrentModificationException() to Triple(ErrorCode.CONCURRENT_MODIFICATION, 409, true),
                LockContentionException() to Triple(ErrorCode.LOCK_CONTENTION, 409, true),
                InsufficientFundsException() to Triple(ErrorCode.INSUFFICIENT_FUNDS, 422, false),
                InsufficientHoldingsException() to Triple(ErrorCode.INSUFFICIENT_HOLDINGS, 422, false),
                ProductNotTradableException() to Triple(ErrorCode.PRODUCT_NOT_TRADABLE, 422, false),
                BelowMinimumAmountException() to Triple(ErrorCode.BELOW_MINIMUM_AMOUNT, 422, false),
                AccountFrozenException() to Triple(ErrorCode.ACCOUNT_FROZEN, 422, false),
                IdempotencyKeyConflictException() to Triple(ErrorCode.IDEMPOTENCY_KEY_CONFLICT, 422, false),
                CurrencyMismatchException("USD", "EUR") to Triple(ErrorCode.CURRENCY_MISMATCH, 422, false),
                InvalidAmountException() to Triple(ErrorCode.INVALID_AMOUNT, 422, false),
                RateLimitExceededException(30L) to Triple(ErrorCode.RATE_LIMIT_EXCEEDED, 429, true),
                PayloadTooLargeException() to Triple(ErrorCode.PAYLOAD_TOO_LARGE, 413, false),
                LedgerImbalanceException() to Triple(ErrorCode.LEDGER_IMBALANCE, 500, false),
                ServiceUnavailableException() to Triple(ErrorCode.SERVICE_UNAVAILABLE, 503, true),
            )

        cases.forEach { (ex, expected) ->
            assertThat(ex.errorCode).isEqualTo(expected.first)
            assertThat(ex.errorCode.httpStatus).isEqualTo(expected.second)
            assertThat(ex.errorCode.retryable).isEqualTo(expected.third)
            assertThat(ex.message).isNotBlank()
        }

        val custom = ValidationException("bad field", listOf(ErrorDetail("amount", "too small")))
        assertThat(custom.details).containsExactly(ErrorDetail("amount", "too small"))
    }
}
