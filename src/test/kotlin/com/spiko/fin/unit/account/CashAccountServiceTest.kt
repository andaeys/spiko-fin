package com.spiko.fin.unit.account

import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.WithdrawCommand
import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.account.application.service.CashAccountService
import com.spiko.fin.account.application.service.CashAccountService.CachedCashOperationReceipt
import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.idempotency.IdempotentResult
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.outbox.OutboxEventEntity
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@DisplayName("CashAccountService Unit Tests")
class CashAccountServiceTest {
    private val fixedInstant = Instant.parse("2026-12-10T06:30:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val meterRegistry = SimpleMeterRegistry()
    private val fintechMetrics = FintechMetrics(meterRegistry)
    private val auditLogger = AuditLogger()
    private val cashAccountRepositoryPort = mockk<CashAccountRepositoryPort>()
    private val postLedgerTransactionUseCase = mockk<PostLedgerTransactionUseCase>()
    private val idempotencyService = mockk<IdempotencyService>()
    private val outboxEventPublisher = mockk<OutboxEventPublisher>()

    private val service =
        CashAccountService(
            cashAccountRepositoryPort = cashAccountRepositoryPort,
            postLedgerTransactionUseCase = postLedgerTransactionUseCase,
            idempotencyService = idempotencyService,
            outboxEventPublisher = outboxEventPublisher,
            clockProvider = clockProvider,
            auditLogger = auditLogger,
            fintechMetrics = fintechMetrics,
        )

    private val userId = UserId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d"))
    private val lowAccountId = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"))
    private val highAccountId = AccountId(UUID.fromString("ffffffff-ffff-7000-8000-000000000009"))

    @Test
    fun `provisionUserCashAccount persists zero-balance USER_CASH wallet and returns snapshot`() {
        val createdSlot = slot<CashAccount>()
        every { cashAccountRepositoryPort.createNew(capture(createdSlot)) } answers { firstArg() }

        val provisioned = service.provisionUserCashAccount(userId = userId, currency = " usd ")

        assertThat(provisioned.userId).isEqualTo(userId)
        assertThat(provisioned.currency).isEqualTo("USD")
        assertThat(provisioned.balance).isEqualTo(Money.zero("USD"))
        assertThat(createdSlot.captured.accountType).isEqualTo(LedgerAccountType.USER_CASH)
        assertThat(createdSlot.captured.status).isEqualTo(AccountStatus.ACTIVE)
        assertThat(createdSlot.captured.updatedAt).isEqualTo(fixedInstant)
    }

    @Test
    fun `getUserCashAccount normalizes currency and throws ResourceNotFoundException when missing`() {
        val account = CashAccount.openUserCash(userId = userId, currency = "USD", now = fixedInstant, id = lowAccountId)
        every { cashAccountRepositoryPort.findByUserIdAndCurrency(userId, "USD") } returns account
        every { cashAccountRepositoryPort.findByUserIdAndCurrency(userId, "EUR") } returns null

        val found = service.getUserCashAccount(userId, " usd ")
        assertThat(found).isEqualTo(account)

        assertThatThrownBy { service.getUserCashAccount(userId, "EUR") }
            .isInstanceOf(ResourceNotFoundException::class.java)
    }

    @Test
    fun `deposit locks and saves in canonical ascending order when userAccountId is lower than clearingAccountId`() {
        val userAccount = userAccount(id = lowAccountId, balance = "100.0000")
        val clearingAccount = clearingAccount(id = highAccountId, balance = "0.0000")

        verifyDepositFlow(
            userAccount = userAccount,
            clearingAccount = clearingAccount,
            expectedOrderedIds = listOf(lowAccountId, highAccountId),
        )
    }

    @Test
    fun `deposit locks and saves in canonical ascending order when userAccountId is higher than clearingAccountId`() {
        val userAccount = userAccount(id = highAccountId, balance = "100.0000")
        val clearingAccount = clearingAccount(id = lowAccountId, balance = "0.0000")

        verifyDepositFlow(
            userAccount = userAccount,
            clearingAccount = clearingAccount,
            expectedOrderedIds = listOf(lowAccountId, highAccountId),
        )
    }

    @Test
    fun `withdraw locks and saves in canonical ascending order when userAccountId is lower than clearingAccountId`() {
        val userAccount = userAccount(id = lowAccountId, balance = "500.0000")
        val clearingAccount = clearingAccount(id = highAccountId, balance = "-500.0000")

        verifyWithdrawFlow(
            userAccount = userAccount,
            clearingAccount = clearingAccount,
            expectedOrderedIds = listOf(lowAccountId, highAccountId),
        )
    }

    @Test
    fun `withdraw locks and saves in canonical ascending order when userAccountId is higher than clearingAccountId`() {
        val userAccount = userAccount(id = highAccountId, balance = "500.0000")
        val clearingAccount = clearingAccount(id = lowAccountId, balance = "-500.0000")

        verifyWithdrawFlow(
            userAccount = userAccount,
            clearingAccount = clearingAccount,
            expectedOrderedIds = listOf(lowAccountId, highAccountId),
        )
    }

    @Test
    fun `replayed deposit returns cached receipt without double-invoking locks, ledger, outbox, or metrics`() {
        val txId = LedgerTransactionId.generate()
        val cached =
            CachedCashOperationReceipt(
                transactionId = txId.value,
                accountId = lowAccountId.value,
                operationType = LedgerReferenceType.DEPOSIT,
                amount = BigDecimal("250.0000"),
                currency = "USD",
                balanceAfter = BigDecimal("250.0000"),
                createdAt = fixedInstant,
            )
        every {
            idempotencyService.execute(
                request = any(),
                responseType = CachedCashOperationReceipt::class.java,
                block = any(),
            )
        } returns IdempotentResult(body = cached, responseStatus = 200, replayed = true)

        val result =
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("250.00"),
                    currency = "USD",
                    idempotencyKey = "dep-replay-001",
                ),
            )

        assertThat(result.replayed).isTrue()
        assertThat(result.transactionId).isEqualTo(txId)
        assertThat(result.accountId).isEqualTo(lowAccountId)
        assertThat(result.amount).isEqualTo(Money.of("250.0000", "USD"))
        assertThat(result.balanceAfter).isEqualTo(Money.of("250.0000", "USD"))

        verify(exactly = 0) { cashAccountRepositoryPort.findAllByIdsForUpdate(any()) }
        verify(exactly = 0) { cashAccountRepositoryPort.save(any()) }
        verify(exactly = 0) { postLedgerTransactionUseCase.post(any()) }
        verify(exactly = 0) { outboxEventPublisher.publish(any(), any(), any(), any()) }
        assertThat(meterRegistry.find(FintechMetrics.METRIC_DEPOSITS_TOTAL).counter()).isNull()
    }

    @Test
    fun `withdraw failure on insufficient funds increments failure metric and does not post ledger`() {
        val userAccount = userAccount(id = highAccountId, balance = "50.0000")
        val clearingAccount = clearingAccount(id = lowAccountId, balance = "-50.0000")
        setupRepositoryForMutation(userAccount, clearingAccount)
        stubIdempotencyFreshExecution()

        assertThatThrownBy {
            service.withdraw(
                WithdrawCommand(
                    userId = userId,
                    amount = BigDecimal("100.00"),
                    currency = "USD",
                    idempotencyKey = "wd-insufficient-001",
                ),
            )
        }.isInstanceOf(InsufficientFundsException::class.java)

        verify(exactly = 0) { cashAccountRepositoryPort.save(any()) }
        verify(exactly = 0) { postLedgerTransactionUseCase.post(any()) }
        verify(exactly = 0) { outboxEventPublisher.publish(any(), any(), any(), any()) }
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_WITHDRAWALS_TOTAL)
                .tag("outcome", "failure")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    @Test
    fun `deposit rejects frozen account and missing accounts with failure metric`() {
        val frozenUser = userAccount(id = highAccountId, balance = "50.0000", status = AccountStatus.FROZEN)
        val clearing = clearingAccount(id = lowAccountId, balance = "-50.0000")
        setupRepositoryForMutation(frozenUser, clearing)
        stubIdempotencyFreshExecution()

        assertThatThrownBy {
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("10.00"),
                    currency = "USD",
                    idempotencyKey = "dep-frozen-001",
                ),
            )
        }.isInstanceOf(AccountFrozenException::class.java)

        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns null
        assertThatThrownBy {
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("10.00"),
                    currency = "USD",
                    idempotencyKey = "dep-missing-001",
                ),
            )
        }.isInstanceOf(ResourceNotFoundException::class.java)

        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_DEPOSITS_TOTAL)
                .tag("outcome", "failure")
                .counter()
                .count(),
        ).isEqualTo(2.0)
    }

    @Test
    fun `deposit rejects invalid amount and overlong description with failure metric`() {
        assertThatThrownBy {
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal.ZERO,
                    currency = "USD",
                    idempotencyKey = "dep-zero-001",
                ),
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("10.00"),
                    currency = "USD",
                    idempotencyKey = "dep-desc-001",
                    description = "x".repeat(501),
                ),
            )
        }.isInstanceOf(ValidationException::class.java)

        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_DEPOSITS_TOTAL)
                .tag("outcome", "failure")
                .counter()
                .count(),
        ).isEqualTo(2.0)
    }

    @Test
    fun `deposit and withdraw reject amounts exceeding single mutation cap at service layer`() {
        assertThatThrownBy {
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("10000000.0001"),
                    currency = "USD",
                    idempotencyKey = "dep-over-cap",
                ),
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        assertThatThrownBy {
            service.withdraw(
                WithdrawCommand(
                    userId = userId,
                    amount = BigDecimal("10000000.0001"),
                    currency = "USD",
                    idempotencyKey = "wd-over-cap",
                ),
            )
        }.isInstanceOf(InvalidAmountException::class.java)

        verify(exactly = 0) { idempotencyService.execute<Any>(any(), any(), any()) }
    }

    @Test
    fun `deposit sanitizes CRLF currency value in failure audit logging`() {
        val spyAuditLogger = mockk<AuditLogger>(relaxed = true)
        val serviceWithAudit =
            CashAccountService(
                cashAccountRepositoryPort = cashAccountRepositoryPort,
                postLedgerTransactionUseCase = postLedgerTransactionUseCase,
                idempotencyService = idempotencyService,
                outboxEventPublisher = outboxEventPublisher,
                clockProvider = clockProvider,
                auditLogger = spyAuditLogger,
                fintechMetrics = fintechMetrics,
            )

        assertThatThrownBy {
            serviceWithAudit.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("10.00"),
                    currency = "US\r\nD",
                    idempotencyKey = "dep-crlf-001",
                ),
            )
        }.isInstanceOf(ValidationException::class.java)

        val detailsSlot = slot<Map<String, Any?>>()
        verify {
            spyAuditLogger.logFinancialEvent(
                event = "CASH_DEPOSIT",
                outcome = "failure",
                actorId = userId.toString(),
                referenceId = "dep-crlf-001",
                details = capture(detailsSlot),
            )
        }
        assertThat(detailsSlot.captured["currency"]).isEqualTo("USD")
    }

    private fun verifyDepositFlow(
        userAccount: CashAccount,
        clearingAccount: CashAccount,
        expectedOrderedIds: List<AccountId>,
    ) {
        val lockOrderSlot = slot<List<AccountId>>()
        val savedAccounts = mutableListOf<CashAccount>()
        val ledgerSlot = slot<PostLedgerTransactionCommand>()
        val idempotencyRequestSlot = slot<IdempotencyRequest>()
        stubMutationSuccess(userAccount, clearingAccount, "DepositCompleted", lockOrderSlot, savedAccounts, ledgerSlot)
        every {
            idempotencyService.execute(
                request = capture(idempotencyRequestSlot),
                responseType = CachedCashOperationReceipt::class.java,
                block = any(),
            )
        } answers {
            val body = thirdArg<() -> CachedCashOperationReceipt>().invoke()
            IdempotentResult(body = body, responseStatus = 200, replayed = false)
        }

        val result =
            service.deposit(
                DepositCommand(
                    userId = userId,
                    amount = BigDecimal("250.00"),
                    currency = " usd ",
                    idempotencyKey = "dep-001",
                    description = "   ",
                ),
            )

        assertThat(lockOrderSlot.captured).containsExactlyElementsOf(expectedOrderedIds)
        assertThat(savedAccounts.map { it.id }).containsExactlyElementsOf(expectedOrderedIds)
        assertThat(result.operationType).isEqualTo(LedgerReferenceType.DEPOSIT)
        assertThat(result.balanceAfter).isEqualTo(Money.of("350.0000", "USD"))
        assertThat(result.replayed).isFalse()

        val ledgerCmd = ledgerSlot.captured
        assertThat(ledgerCmd.referenceType).isEqualTo(LedgerReferenceType.DEPOSIT)
        assertThat(ledgerCmd.description).isEqualTo("Cash deposit (250.0000 USD)")
        assertThat(ledgerCmd.entries[0].entryType).isEqualTo(LedgerEntryType.DEBIT)
        assertThat(ledgerCmd.entries[0].accountId).isEqualTo(clearingAccount.id)
        assertThat(ledgerCmd.entries[1].entryType).isEqualTo(LedgerEntryType.CREDIT)
        assertThat(ledgerCmd.entries[1].accountId).isEqualTo(userAccount.id)
        assertThat(idempotencyRequestSlot.captured.operation).isEqualTo("cash_deposit")
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_DEPOSITS_TOTAL)
                .tag("outcome", "success")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    private fun verifyWithdrawFlow(
        userAccount: CashAccount,
        clearingAccount: CashAccount,
        expectedOrderedIds: List<AccountId>,
    ) {
        val lockOrderSlot = slot<List<AccountId>>()
        val savedAccounts = mutableListOf<CashAccount>()
        val ledgerSlot = slot<PostLedgerTransactionCommand>()
        stubMutationSuccess(
            userAccount,
            clearingAccount,
            "WithdrawalCompleted",
            lockOrderSlot,
            savedAccounts,
            ledgerSlot,
        )
        stubIdempotencyFreshExecution()

        val result =
            service.withdraw(
                WithdrawCommand(
                    userId = userId,
                    amount = BigDecimal("125.50"),
                    currency = "USD",
                    idempotencyKey = "wd-001",
                    description = "Bank transfer out",
                ),
            )

        assertThat(lockOrderSlot.captured).containsExactlyElementsOf(expectedOrderedIds)
        assertThat(savedAccounts.map { it.id }).containsExactlyElementsOf(expectedOrderedIds)
        assertThat(result.operationType).isEqualTo(LedgerReferenceType.WITHDRAW)
        assertThat(result.balanceAfter).isEqualTo(Money.of("374.5000", "USD"))
        assertThat(result.replayed).isFalse()

        val ledgerCmd = ledgerSlot.captured
        assertThat(ledgerCmd.referenceType).isEqualTo(LedgerReferenceType.WITHDRAW)
        assertThat(ledgerCmd.description).isEqualTo("Bank transfer out")
        assertThat(ledgerCmd.entries[0].accountId).isEqualTo(userAccount.id)
        assertThat(ledgerCmd.entries[0].entryType).isEqualTo(LedgerEntryType.DEBIT)
        assertThat(ledgerCmd.entries[1].accountId).isEqualTo(clearingAccount.id)
        assertThat(ledgerCmd.entries[1].entryType).isEqualTo(LedgerEntryType.CREDIT)
        assertThat(
            meterRegistry
                .get(FintechMetrics.METRIC_WITHDRAWALS_TOTAL)
                .tag("outcome", "success")
                .counter()
                .count(),
        ).isEqualTo(1.0)
    }

    @Suppress("LongParameterList")
    private fun stubMutationSuccess(
        userAccount: CashAccount,
        clearingAccount: CashAccount,
        eventType: String,
        lockOrderSlot: io.mockk.CapturingSlot<List<AccountId>>,
        savedAccounts: MutableList<CashAccount>,
        ledgerSlot: io.mockk.CapturingSlot<PostLedgerTransactionCommand>,
    ) {
        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns userAccount.id
        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_CASH_CLEARING, "USD")
        } returns clearingAccount.id
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(capture(lockOrderSlot)) } returns
            linkedMapOf(userAccount.id to userAccount, clearingAccount.id to clearingAccount)
        every { cashAccountRepositoryPort.save(capture(savedAccounts)) } answers { firstArg() }
        every { postLedgerTransactionUseCase.post(capture(ledgerSlot)) } answers {
            val cmd = firstArg<PostLedgerTransactionCommand>()
            LedgerTransaction.create(
                referenceType = cmd.referenceType,
                referenceId = cmd.referenceId,
                description = cmd.description,
                entries = cmd.entries,
                createdAt = fixedInstant,
            )
        }
        every {
            outboxEventPublisher.publish(
                aggregateType = "CASH_ACCOUNT",
                aggregateId = userAccount.id.value,
                eventType = eventType,
                payload = any(),
            )
        } returns mockk<OutboxEventEntity>()
    }

    private fun setupRepositoryForMutation(
        userAccount: CashAccount,
        clearingAccount: CashAccount,
    ) {
        every { cashAccountRepositoryPort.findIdByUserIdAndCurrency(userId, "USD") } returns userAccount.id
        every {
            cashAccountRepositoryPort.findSystemAccountId(LedgerAccountType.SYSTEM_CASH_CLEARING, "USD")
        } returns clearingAccount.id
        every { cashAccountRepositoryPort.findAllByIdsForUpdate(any()) } returns
            linkedMapOf(userAccount.id to userAccount, clearingAccount.id to clearingAccount)
    }

    private fun stubIdempotencyFreshExecution() {
        every {
            idempotencyService.execute(
                request = any(),
                responseType = CachedCashOperationReceipt::class.java,
                block = any(),
            )
        } answers {
            val body = thirdArg<() -> CachedCashOperationReceipt>().invoke()
            IdempotentResult(body = body, responseStatus = 200, replayed = false)
        }
    }

    private fun userAccount(
        id: AccountId,
        balance: String,
        status: AccountStatus = AccountStatus.ACTIVE,
    ): CashAccount =
        CashAccount(
            id = id,
            userId = userId,
            accountType = LedgerAccountType.USER_CASH,
            balance = Money.of(balance, "USD"),
            status = status,
            version = 0L,
            updatedAt = fixedInstant,
        )

    private fun clearingAccount(
        id: AccountId,
        balance: String,
    ): CashAccount =
        CashAccount(
            id = id,
            userId = null,
            accountType = LedgerAccountType.SYSTEM_CASH_CLEARING,
            balance = Money.of(balance, "USD"),
            status = AccountStatus.ACTIVE,
            version = 0L,
            updatedAt = fixedInstant,
        )
}
