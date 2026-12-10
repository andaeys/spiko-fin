package com.spiko.fin.ledger.adapter.`in`.web

import com.spiko.fin.ledger.application.port.`in`.QueryLedgerUseCase
import com.spiko.fin.ledger.application.port.`in`.QueryUserLedgerCommand
import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.web.ApiErrorResponseWriter
import com.spiko.fin.shared.web.ApiResponse
import com.spiko.fin.shared.web.AuthenticatedUser
import com.spiko.fin.shared.web.CurrentUser
import com.spiko.fin.shared.web.PageResponse
import com.spiko.fin.shared.web.PaginationMeta
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * REST adapter exposing authenticated investor ledger history and privileged accounting reconciliation.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Ledger", description = "Double-entry ledger history and full-system accounting reconciliation")
class LedgerController(
    private val queryLedgerUseCase: QueryLedgerUseCase,
    private val reconcileLedgerUseCase: ReconcileLedgerUseCase,
    private val responseWriter: ApiErrorResponseWriter,
) {
    @GetMapping("/ledger/me")
    @PreAuthorize("hasRole('INVESTOR')")
    @Operation(summary = "Retrieve paginated double-entry ledger entries for the authenticated investor")
    fun myLedger(
        @CurrentUser currentUser: AuthenticatedUser,
        @RequestParam(defaultValue = Money.DEFAULT_CURRENCY) currency: String,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<PageResponse<LedgerEntryResponse>>> {
        val entryPage =
            queryLedgerUseCase.getUserLedger(
                QueryUserLedgerCommand(
                    userId = currentUser.userId,
                    currency = currency,
                    page = page,
                    size = size,
                ),
            )
        val items = entryPage.items.map(LedgerEntryResponse::from)
        val paginationMeta =
            PaginationMeta(
                page = entryPage.page,
                size = entryPage.size,
                totalElements = entryPage.totalElements,
                totalPages = entryPage.totalPages,
                hasNext = entryPage.hasNext,
                hasPrevious = entryPage.hasPrevious,
            )
        return ResponseEntity.ok(
            ApiResponse.ok(
                data = PageResponse(items = items, pagination = paginationMeta),
                meta = responseWriter.buildMeta(pagination = paginationMeta),
            ),
        )
    }

    @GetMapping("/admin/ledger/reconcile")
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR')")
    @Operation(summary = "Run double-entry transaction and account balance reconciliation across the ledger")
    fun reconcile(): ResponseEntity<ApiResponse<ReconciliationResponse>> {
        val report = reconcileLedgerUseCase.reconcile()
        return ResponseEntity.ok(
            ApiResponse.ok(
                data = ReconciliationResponse.from(report),
                meta = responseWriter.buildMeta(),
            ),
        )
    }
}
