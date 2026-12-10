package com.spiko.fin.account.adapter.`in`.web

import com.spiko.fin.account.application.port.`in`.CashTransactionResult
import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.DepositUseCase
import com.spiko.fin.account.application.port.`in`.GetAccountBalanceUseCase
import com.spiko.fin.account.application.port.`in`.WithdrawCommand
import com.spiko.fin.account.application.port.`in`.WithdrawUseCase
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/**
 * REST adapter exposing investor cash wallet lookup, deposits, and withdrawals.
 */
@RestController
@RequestMapping("/api/v1/accounts")
@Tag(name = "Accounts", description = "Investor cash wallet balance, deposits, and withdrawals")
class CashAccountController(
    private val getAccountBalanceUseCase: GetAccountBalanceUseCase,
    private val depositUseCase: DepositUseCase,
    private val withdrawUseCase: WithdrawUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping("/me")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Retrieve the authenticated investor's cash wallet balance")
    fun getMyAccount(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestParam(defaultValue = Money.DEFAULT_CURRENCY) currency: String,
    ): ResponseEntity<ApiResponse<CashAccountResponse>> {
        val account = getAccountBalanceUseCase.getUserCashAccount(currentUser.userId, currency)
        return ResponseEntity.ok(
            ApiResponse.ok(CashAccountResponse.from(account), responseWriter.buildMeta()),
        )
    }

    @PostMapping("/deposit")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Credit funds to the authenticated investor's cash wallet idempotently")
    fun deposit(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestHeader(IdempotencyService.HEADER_IDEMPOTENCY_KEY) idempotencyKey: String,
        @Valid @RequestBody request: CashMutationRequest,
    ): ResponseEntity<ApiResponse<CashTransactionResponse>> {
        val validatedKey = IdempotencyService.validateKey(idempotencyKey)
        val amount = requireAmount(request.amount)
        val result =
            depositUseCase.deposit(
                DepositCommand(
                    userId = currentUser.userId,
                    amount = amount,
                    currency = request.currency,
                    idempotencyKey = validatedKey,
                    description = request.description,
                ),
            )
        return buildTransactionResponse(result)
    }

    @PostMapping("/withdraw")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Debit funds from the authenticated investor's cash wallet idempotently")
    fun withdraw(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestHeader(IdempotencyService.HEADER_IDEMPOTENCY_KEY) idempotencyKey: String,
        @Valid @RequestBody request: CashMutationRequest,
    ): ResponseEntity<ApiResponse<CashTransactionResponse>> {
        val validatedKey = IdempotencyService.validateKey(idempotencyKey)
        val amount = requireAmount(request.amount)
        val result =
            withdrawUseCase.withdraw(
                WithdrawCommand(
                    userId = currentUser.userId,
                    amount = amount,
                    currency = request.currency,
                    idempotencyKey = validatedKey,
                    description = request.description,
                ),
            )
        return buildTransactionResponse(result)
    }

    private fun requireAmount(amount: BigDecimal?): BigDecimal =
        amount ?: throw ValidationException(
            message = "Amount is required.",
            details = listOf(ErrorDetail(field = "amount", reason = "Amount is required")),
        )

    private fun buildTransactionResponse(
        result: CashTransactionResult,
    ): ResponseEntity<ApiResponse<CashTransactionResponse>> {
        val builder = ResponseEntity.ok()
        if (result.replayed) {
            builder.header(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true")
        }
        return builder.body(
            ApiResponse.ok(CashTransactionResponse.from(result), responseWriter.buildMeta()),
        )
    }
}
