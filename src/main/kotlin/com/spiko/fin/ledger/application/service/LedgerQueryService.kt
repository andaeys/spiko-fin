package com.spiko.fin.ledger.application.service

import com.spiko.fin.ledger.application.port.`in`.LedgerEntryPage
import com.spiko.fin.ledger.application.port.`in`.QueryLedgerUseCase
import com.spiko.fin.ledger.application.port.`in`.QueryUserLedgerCommand
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ValidationException
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Read-only query service returning paginated double-entry ledger history for an investor.
 */
@Service
class LedgerQueryService(
    private val ledgerRepositoryPort: LedgerRepositoryPort,
) : QueryLedgerUseCase {
    @Observed(name = "spiko.ledger.query")
    @Transactional(readOnly = true)
    override fun getUserLedger(command: QueryUserLedgerCommand): LedgerEntryPage {
        val currency = Money.validateCurrency(command.currency)
        if (command.page < 0) {
            throw ValidationException(
                message = "Page index must be non-negative.",
                details = listOf(ErrorDetail(field = "page", reason = "Must be greater than or equal to 0")),
            )
        }
        if (command.size !in 1..QueryUserLedgerCommand.MAX_SIZE) {
            throw ValidationException(
                message = "Page size must be between 1 and ${QueryUserLedgerCommand.MAX_SIZE}.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "size",
                            reason = "Must be between 1 and ${QueryUserLedgerCommand.MAX_SIZE}",
                        ),
                    ),
            )
        }
        return ledgerRepositoryPort.findUserLedgerEntries(
            userId = command.userId,
            currency = currency,
            page = command.page,
            size = command.size,
        )
    }
}
