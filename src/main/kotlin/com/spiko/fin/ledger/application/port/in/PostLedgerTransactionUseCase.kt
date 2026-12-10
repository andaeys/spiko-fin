package com.spiko.fin.ledger.application.port.`in`

import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import java.util.UUID

data class PostLedgerTransactionCommand(
    val referenceType: LedgerReferenceType,
    val referenceId: UUID,
    val description: String,
    val entries: List<LedgerEntryDraft>,
)

interface PostLedgerTransactionUseCase {
    fun post(command: PostLedgerTransactionCommand): LedgerTransaction
}
