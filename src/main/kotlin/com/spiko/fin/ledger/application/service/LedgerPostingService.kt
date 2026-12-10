package com.spiko.fin.ledger.application.service

import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.shared.domain.ClockProvider
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Application service enforcing balanced double-entry posting within an active caller transaction.
 */
@Service
class LedgerPostingService(
    private val ledgerRepositoryPort: LedgerRepositoryPort,
    private val clockProvider: ClockProvider,
) : PostLedgerTransactionUseCase {
    @Observed(name = "spiko.ledger.post")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun post(command: PostLedgerTransactionCommand): LedgerTransaction {
        val transaction =
            LedgerTransaction.create(
                referenceType = command.referenceType,
                referenceId = command.referenceId,
                description = command.description,
                entries = command.entries,
                createdAt = clockProvider.now(),
            )
        return ledgerRepositoryPort.save(transaction)
    }
}
