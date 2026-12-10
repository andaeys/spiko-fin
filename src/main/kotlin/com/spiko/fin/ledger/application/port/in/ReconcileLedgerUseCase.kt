package com.spiko.fin.ledger.application.port.`in`

import com.spiko.fin.ledger.domain.ReconciliationReport

interface ReconcileLedgerUseCase {
    fun reconcile(): ReconciliationReport
}
