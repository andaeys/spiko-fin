package com.spiko.fin.unit.ledger

import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.application.service.ReconciliationService
import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.TransactionImbalance
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("ReconciliationService Unit Tests")
class ReconciliationServiceTest {
    private val fixedInstant = Instant.parse("2026-12-10T06:40:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val ledgerRepositoryPort = mockk<LedgerRepositoryPort>()
    private val meterRegistry = SimpleMeterRegistry()
    private val fintechMetrics = FintechMetrics(meterRegistry)
    private val auditLogger = spyk(AuditLogger())

    private val service =
        ReconciliationService(
            ledgerRepositoryPort = ledgerRepositoryPort,
            clockProvider = clockProvider,
            auditLogger = auditLogger,
            fintechMetrics = fintechMetrics,
        )

    @Test
    fun `reconcile returns balanced report without recording failure metric or drift audit event`() {
        every { ledgerRepositoryPort.countTransactions() } returns 42L
        every { ledgerRepositoryPort.countAccounts() } returns 7L
        every { ledgerRepositoryPort.findUnbalancedTransactions() } returns emptyList()
        every { ledgerRepositoryPort.findAccountBalanceDiscrepancies() } returns emptyList()

        val report = service.reconcile()

        assertThat(report.checkedAt).isEqualTo(fixedInstant)
        assertThat(report.balanced).isTrue()
        assertThat(report.transactionsChecked).isEqualTo(42L)
        assertThat(report.accountsChecked).isEqualTo(7L)
        assertThat(report.unbalancedTransactionsCount).isZero()
        assertThat(report.accountDiscrepanciesCount).isZero()
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_RECONCILIATION_FAILURES)
                .counter()
                .count(),
        ).isZero()
        verify(exactly = 0) {
            auditLogger.logFinancialEvent(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `reconcile increments failure metric and logs audit event when drift is detected`() {
        val imbalancedTx =
            TransactionImbalance(
                transactionId = LedgerTransactionId.generate(),
                currency = "USD",
                totalDebits = Money.of("100.00"),
                totalCredits = Money.of("99.50"),
                discrepancy = Money.of("0.50"),
            )
        val accountDiscrepancy =
            AccountBalanceDiscrepancy(
                accountId = AccountId.generate(),
                accountType = LedgerAccountType.USER_CASH,
                currency = "USD",
                recordedBalance = Money.of("500.00"),
                ledgerBalance = Money.of("499.50"),
                discrepancy = Money.of("0.50"),
            )

        every { ledgerRepositoryPort.countTransactions() } returns 15L
        every { ledgerRepositoryPort.countAccounts() } returns 4L
        every { ledgerRepositoryPort.findUnbalancedTransactions() } returns listOf(imbalancedTx)
        every { ledgerRepositoryPort.findAccountBalanceDiscrepancies() } returns listOf(accountDiscrepancy)

        val report = service.reconcile()

        assertThat(report.balanced).isFalse()
        assertThat(report.unbalancedTransactionsCount).isEqualTo(1)
        assertThat(report.accountDiscrepanciesCount).isEqualTo(1)
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_RECONCILIATION_FAILURES)
                .counter()
                .count(),
        ).isEqualTo(1.0)
        verify(exactly = 1) {
            auditLogger.logFinancialEvent(
                event = "LEDGER_RECONCILIATION_DRIFT",
                outcome = "DRIFT_DETECTED",
                actorId = "system",
                referenceId = fixedInstant.toString(),
                details =
                    mapOf(
                        "unbalancedTransactionsCount" to 1,
                        "accountDiscrepanciesCount" to 1,
                    ),
            )
        }
    }
}
