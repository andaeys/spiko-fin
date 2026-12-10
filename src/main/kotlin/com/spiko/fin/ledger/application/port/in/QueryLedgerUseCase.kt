package com.spiko.fin.ledger.application.port.`in`

import com.spiko.fin.ledger.domain.LedgerEntryDetail
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId

data class QueryUserLedgerCommand(
    val userId: UserId,
    val currency: String = Money.DEFAULT_CURRENCY,
    val page: Int = DEFAULT_PAGE,
    val size: Int = DEFAULT_SIZE,
) {
    companion object {
        const val DEFAULT_PAGE = 0
        const val DEFAULT_SIZE = 20
        const val MAX_SIZE = 100
    }
}

data class LedgerEntryPage(
    val items: List<LedgerEntryDetail>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)

interface QueryLedgerUseCase {
    fun getUserLedger(command: QueryUserLedgerCommand): LedgerEntryPage
}
