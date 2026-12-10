package com.spiko.fin.integration

import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.DepositUseCase
import com.spiko.fin.account.application.port.`in`.WithdrawCommand
import com.spiko.fin.account.application.port.`in`.WithdrawUseCase
import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.auth.application.port.`in`.RegisterCommand
import com.spiko.fin.auth.application.port.`in`.RegisterResult
import com.spiko.fin.auth.application.port.`in`.RegisterUseCase
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.LedgerImbalanceException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.UUID

@DisplayName("Phase 5 Multi-Table Transactional Atomicity & Rollback Integration Tests")
class AtomicityRollbackTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var registerUseCase: RegisterUseCase

    @Autowired
    private lateinit var depositUseCase: DepositUseCase

    @Autowired
    private lateinit var withdrawUseCase: WithdrawUseCase

    @Autowired
    private lateinit var postLedgerTransactionUseCase: PostLedgerTransactionUseCase

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @Autowired
    private lateinit var cashAccountRepositoryPort: CashAccountRepositoryPort

    @Autowired
    private lateinit var outboxEventPublisher: OutboxEventPublisher

    @Autowired
    private lateinit var clockProvider: ClockProvider

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Test
    fun `insufficient funds rolls back all 5 tables and allows retry with same idempotency key after funding`() {
        val registered = registerInvestor("atomic-case1-${UuidV7.next()}@spiko.fin")
        val retryKey = "atomic-wd-${UuidV7.next()}"
        val before = captureTableSnapshot(registered.user.id.value, registered.cashAccountId.value, retryKey)

        assertThatThrownBy {
            withdrawUseCase.withdraw(
                WithdrawCommand(
                    userId = registered.user.id,
                    amount = BigDecimal("200.00"),
                    currency = "USD",
                    idempotencyKey = retryKey,
                    description = "Insufficient balance withdrawal",
                ),
            )
        }.isInstanceOf(InsufficientFundsException::class.java)

        assertSnapshotUnchanged(before, registered.user.id.value, registered.cashAccountId.value, retryKey)

        depositUseCase.deposit(
            DepositCommand(
                userId = registered.user.id,
                amount = BigDecimal("250.00"),
                currency = "USD",
                idempotencyKey = "atomic-fund-${UuidV7.next()}",
                description = "Funding before retry",
            ),
        )

        val retryResult =
            withdrawUseCase.withdraw(
                WithdrawCommand(
                    userId = registered.user.id,
                    amount = BigDecimal("200.00"),
                    currency = "USD",
                    idempotencyKey = retryKey,
                    description = "Insufficient balance withdrawal",
                ),
            )
        assertThat(retryResult.replayed).isFalse()
        assertThat(retryResult.balanceAfter).isEqualTo(Money.of("50.0000", "USD"))
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    @Test
    fun `simulated mid-transaction post-outbox failure rolls back all 5 tables atomically`() {
        val registered = registerInvestor("atomic-case2-${UuidV7.next()}@spiko.fin")
        val idempotencyKey = "atomic-crash-${UuidV7.next()}"
        val before = captureTableSnapshot(registered.user.id.value, registered.cashAccountId.value, idempotencyKey)

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                depositUseCase.deposit(
                    DepositCommand(
                        userId = registered.user.id,
                        amount = BigDecimal("500.00"),
                        currency = "USD",
                        idempotencyKey = idempotencyKey,
                        description = "Deposit before simulated crash",
                    ),
                )
                error("Simulated post-outbox crash")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        assertSnapshotUnchanged(before, registered.user.id.value, registered.cashAccountId.value, idempotencyKey)
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    @Test
    fun `unbalanced ledger posting inside shared transaction rolls back cash_accounts and outbox_events`() {
        val registered = registerInvestor("atomic-case3-${UuidV7.next()}@spiko.fin")
        val clearingAccountId =
            checkNotNull(
                cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_CASH_CLEARING, "USD"),
            )
        val before = captureTableSnapshot(registered.user.id.value, registered.cashAccountId.value, "unused-key")

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                val locked = cashAccountRepositoryPort.findAllByIdsForUpdate(listOf(registered.cashAccountId))
                val account = checkNotNull(locked[registered.cashAccountId])
                val updated = cashAccountRepositoryPort.save(account.credit(Money.of("100.00"), clockProvider.now()))

                outboxEventPublisher.publish(
                    aggregateType = "CASH_ACCOUNT",
                    aggregateId = registered.cashAccountId.value,
                    eventType = "UnbalancedTxEvent",
                    payload = mapOf("accountId" to registered.cashAccountId.value.toString()),
                )

                postUnbalancedTransaction(registered.cashAccountId, clearingAccountId, updated.balance)
            }
        }.isInstanceOf(LedgerImbalanceException::class.java)

        assertSnapshotUnchanged(before, registered.user.id.value, registered.cashAccountId.value, "unused-key")
        assertThat(reconcileLedgerUseCase.reconcile().balanced).isTrue()
    }

    private fun postUnbalancedTransaction(
        userAccountId: AccountId,
        clearingAccountId: AccountId,
        userBalanceAfter: Money,
    ) {
        postLedgerTransactionUseCase.post(
            PostLedgerTransactionCommand(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Intentionally unbalanced test posting",
                entries =
                    listOf(
                        LedgerEntryDraft(
                            accountId = userAccountId,
                            entryType = LedgerEntryType.CREDIT,
                            amount = Money.of("100.00"),
                            balanceAfter = userBalanceAfter,
                        ),
                        LedgerEntryDraft(
                            accountId = clearingAccountId,
                            entryType = LedgerEntryType.DEBIT,
                            amount = Money.of("50.00"),
                            balanceAfter = Money.of("-50.00"),
                        ),
                    ),
            ),
        )
    }

    private fun registerInvestor(email: String): RegisterResult =
        registerUseCase.register(
            RegisterCommand(
                email = email,
                password = "StrongPassword123!",
                fullName = "Atomicity Investor",
            ),
        )

    private fun captureTableSnapshot(
        userId: UUID,
        accountId: UUID,
        idempotencyKey: String,
    ): TableSnapshot =
        TableSnapshot(
            userBalance = queryBalance(accountId),
            clearingBalance = queryBalance(SYSTEM_CASH_CLEARING_ACCOUNT_ID),
            ledgerTxCount = queryCount("SELECT COUNT(*) FROM ledger_transactions"),
            ledgerEntryCount = queryCount("SELECT COUNT(*) FROM ledger_entries"),
            idempotencyCount = queryIdempotencyCount(userId, idempotencyKey),
            outboxCount = queryOutboxCount(accountId),
        )

    private fun assertSnapshotUnchanged(
        before: TableSnapshot,
        userId: UUID,
        accountId: UUID,
        idempotencyKey: String,
    ) {
        assertThat(queryBalance(accountId)).isEqualByComparingTo(before.userBalance)
        assertThat(queryBalance(SYSTEM_CASH_CLEARING_ACCOUNT_ID)).isEqualByComparingTo(before.clearingBalance)
        assertThat(queryCount("SELECT COUNT(*) FROM ledger_transactions")).isEqualTo(before.ledgerTxCount)
        assertThat(queryCount("SELECT COUNT(*) FROM ledger_entries")).isEqualTo(before.ledgerEntryCount)
        assertThat(queryIdempotencyCount(userId, idempotencyKey)).isEqualTo(before.idempotencyCount)
        assertThat(queryOutboxCount(accountId)).isEqualTo(before.outboxCount)
    }

    private fun queryBalance(accountId: UUID): BigDecimal =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT balance FROM cash_accounts WHERE id = ?",
                BigDecimal::class.java,
                accountId,
            ),
        )

    private fun queryCount(sql: String): Int = checkNotNull(jdbcTemplate.queryForObject(sql, Int::class.java))

    private fun queryIdempotencyCount(
        userId: UUID,
        idempotencyKey: String,
    ): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?",
                Int::class.java,
                userId,
                idempotencyKey,
            ),
        )

    private fun queryOutboxCount(aggregateId: UUID): Int =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Int::class.java,
                aggregateId,
            ),
        )

    private data class TableSnapshot(
        val userBalance: BigDecimal,
        val clearingBalance: BigDecimal,
        val ledgerTxCount: Int,
        val ledgerEntryCount: Int,
        val idempotencyCount: Int,
        val outboxCount: Int,
    )

    companion object {
        private val SYSTEM_CASH_CLEARING_ACCOUNT_ID: UUID =
            UUID.fromString("00000000-0000-7000-8000-000000000001")
    }
}
