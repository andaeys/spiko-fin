package com.spiko.fin.ledger.application.service

import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.domain.ReconciliationReport
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Full-system double-entry accounting reconciliation service verifying both per-transaction
 * debit/credit balance and account cached balance vs. ledger entry sums.
 */
@Service
class ReconciliationService(
    private val ledgerRepositoryPort: LedgerRepositoryPort,
    private val clockProvider: ClockProvider,
    private val auditLogger: AuditLogger,
    private val fintechMetrics: FintechMetrics,
) : ReconcileLedgerUseCase {
    private val log = KotlinLogging.logger {}

    @Observed(name = "spiko.ledger.reconcile")
    @Transactional(readOnly = true)
    override fun reconcile(): ReconciliationReport {
        val checkedAt = clockProvider.now()
        val transactionsChecked = ledgerRepositoryPort.countTransactions()
        val accountsChecked = ledgerRepositoryPort.countAccounts()
        val transactionImbalances = ledgerRepositoryPort.findUnbalancedTransactions()
        val accountDiscrepancies = ledgerRepositoryPort.findAccountBalanceDiscrepancies()

        val report =
            ReconciliationReport(
                checkedAt = checkedAt,
                transactionsChecked = transactionsChecked,
                accountsChecked = accountsChecked,
                transactionImbalances = transactionImbalances,
                accountDiscrepancies = accountDiscrepancies,
            )

        if (!report.balanced) {
            fintechMetrics.recordReconciliationFailure()
            log.error {
                "Ledger reconciliation detected drift: " +
                    "unbalancedTransactions=${report.unbalancedTransactionsCount}, " +
                    "accountDiscrepancies=${report.accountDiscrepanciesCount}"
            }
            auditLogger.logFinancialEvent(
                event = "LEDGER_RECONCILIATION_DRIFT",
                outcome = "DRIFT_DETECTED",
                actorId = "system",
                referenceId = checkedAt.toString(),
                details =
                    mapOf(
                        "unbalancedTransactionsCount" to report.unbalancedTransactionsCount,
                        "accountDiscrepanciesCount" to report.accountDiscrepanciesCount,
                    ),
            )
        } else {
            log.info {
                "Ledger reconciliation clean: transactionsChecked=$transactionsChecked, " +
                    "accountsChecked=$accountsChecked"
            }
        }

        return report
    }
}
