package com.spiko.fin.account.application.service

import com.spiko.fin.account.application.port.`in`.CashAccountProvisioningPort
import com.spiko.fin.account.application.port.`in`.CashTransactionResult
import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.DepositUseCase
import com.spiko.fin.account.application.port.`in`.GetAccountBalanceUseCase
import com.spiko.fin.account.application.port.`in`.ProvisionedCashAccount
import com.spiko.fin.account.application.port.`in`.WithdrawCommand
import com.spiko.fin.account.application.port.`in`.WithdrawUseCase
import com.spiko.fin.account.application.port.out.CashAccountRepositoryPort
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionUseCase
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CanonicalLockOrder
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.DomainException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.idempotency.IdempotencyRequest
import com.spiko.fin.shared.idempotency.IdempotencyService
import com.spiko.fin.shared.observability.AuditLogger
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.outbox.OutboxEventPublisher
import io.micrometer.observation.annotation.Observed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Application service governing investor cash wallet provisioning, balance lookup,
 * and idempotent double-entry deposits and withdrawals with canonical lock ordering.
 */
@Service
class CashAccountService(
    private val cashAccountRepositoryPort: CashAccountRepositoryPort,
    private val postLedgerTransactionUseCase: PostLedgerTransactionUseCase,
    private val idempotencyService: IdempotencyService,
    private val outboxEventPublisher: OutboxEventPublisher,
    private val clockProvider: ClockProvider,
    private val auditLogger: AuditLogger,
    private val fintechMetrics: FintechMetrics,
) : CashAccountProvisioningPort,
    GetAccountBalanceUseCase,
    DepositUseCase,
    WithdrawUseCase {
    @Observed(name = "spiko.account.provision")
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun provisionUserCashAccount(
        userId: UserId,
        currency: String,
    ): ProvisionedCashAccount {
        val newAccount =
            CashAccount.openUserCash(
                userId = userId,
                currency = currency,
                now = clockProvider.now(),
            )
        val saved = cashAccountRepositoryPort.createNew(newAccount)
        return ProvisionedCashAccount(
            accountId = saved.id,
            userId = userId,
            currency = saved.currency,
            balance = saved.balance,
        )
    }

    @Observed(name = "spiko.account.balance")
    @Transactional(readOnly = true)
    override fun getUserCashAccount(
        userId: UserId,
        currency: String,
    ): CashAccount {
        val normalizedCurrency = Money.validateCurrency(currency)
        return cashAccountRepositoryPort.findByUserIdAndCurrency(userId, normalizedCurrency)
            ?: throw ResourceNotFoundException(
                message = "Cash account not found for currency '$normalizedCurrency'.",
            )
    }

    @Observed(name = "spiko.account.deposit")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun deposit(command: DepositCommand): CashTransactionResult =
        executeCashMutation(
            CashMutationSpec(
                userId = command.userId,
                amount = command.amount,
                currency = command.currency,
                idempotencyKey = command.idempotencyKey,
                description = command.description,
                operation = CashOperationType.DEPOSIT,
            ),
        )

    @Observed(name = "spiko.account.withdraw")
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    override fun withdraw(command: WithdrawCommand): CashTransactionResult =
        executeCashMutation(
            CashMutationSpec(
                userId = command.userId,
                amount = command.amount,
                currency = command.currency,
                idempotencyKey = command.idempotencyKey,
                description = command.description,
                operation = CashOperationType.WITHDRAW,
            ),
        )

    private fun executeCashMutation(spec: CashMutationSpec): CashTransactionResult =
        try {
            val normalizedCurrency = Money.validateCurrency(spec.currency)
            val money = Money.of(spec.amount, normalizedCurrency).requirePositive("amount")
            requireWithinSingleMutationLimit(money)
            val description = normalizeDescription(spec.description, spec.operation, money)

            val idempotentResult =
                idempotencyService.execute(
                    request =
                        IdempotencyRequest(
                            userId = spec.userId.value,
                            idempotencyKey = spec.idempotencyKey,
                            operation = spec.operation.operationName,
                            requestPayload =
                                CashIdempotencyPayload(
                                    operation = spec.operation.operationName,
                                    amount = money.toPlainString(),
                                    currency = normalizedCurrency,
                                ),
                            responseStatus = HTTP_OK,
                        ),
                    responseType = CachedCashOperationReceipt::class.java,
                ) {
                    executeClaimedMutation(spec = spec, money = money, description = description)
                }

            toTransactionResult(idempotentResult.body, idempotentResult.replayed)
        } catch (ex: DomainException) {
            recordOutcomeMetric(spec.operation, OUTCOME_FAILURE)
            auditLogger.logFinancialEvent(
                event = spec.operation.auditEvent,
                outcome = OUTCOME_FAILURE,
                actorId = spec.userId.toString(),
                referenceId = AuditLogger.sanitizeReferenceId(spec.idempotencyKey),
                details =
                    mapOf(
                        "errorCode" to ex.errorCode.name,
                        "currency" to AuditLogger.sanitizeReferenceId(spec.currency),
                    ),
            )
            throw ex
        }

    private fun executeClaimedMutation(
        spec: CashMutationSpec,
        money: Money,
        description: String,
    ): CachedCashOperationReceipt {
        val userAccountId =
            cashAccountRepositoryPort.findIdByUserIdAndCurrency(spec.userId, money.currency)
                ?: throw ResourceNotFoundException("Cash account not found for currency '${money.currency}'.")
        val clearingAccountId =
            cashAccountRepositoryPort.findSystemAccountId(
                LedgerAccountType.SYSTEM_CASH_CLEARING,
                money.currency,
            ) ?: throw ResourceNotFoundException(
                "System clearing account not found for currency '${money.currency}'.",
            )

        val persisted =
            mutateAndPersistInCanonicalOrder(
                userAccountId = userAccountId,
                clearingAccountId = clearingAccountId,
                money = money,
                operation = spec.operation,
            )

        return recordLedgerAndEvents(
            spec = spec,
            persisted = persisted,
            money = money,
            description = description,
        )
    }

    private fun mutateAndPersistInCanonicalOrder(
        userAccountId: AccountId,
        clearingAccountId: AccountId,
        money: Money,
        operation: CashOperationType,
    ): PersistedAccountPair {
        val orderedIds = CanonicalLockOrder.orderAccountIds(listOf(userAccountId, clearingAccountId))
        val lockedAccounts = cashAccountRepositoryPort.findAllByIdsForUpdate(orderedIds)
        val userAccount =
            lockedAccounts[userAccountId]
                ?: throw ResourceNotFoundException("Cash account '$userAccountId' not found.")
        val clearingAccount =
            lockedAccounts[clearingAccountId]
                ?: throw ResourceNotFoundException("System clearing account '$clearingAccountId' not found.")

        val now = clockProvider.now()
        val (updatedUser, updatedClearing) =
            when (operation) {
                CashOperationType.DEPOSIT ->
                    userAccount.credit(money, now) to clearingAccount.debit(money, now)
                CashOperationType.WITHDRAW ->
                    userAccount.debit(money, now) to clearingAccount.credit(money, now)
            }

        val updatedById = mapOf(updatedUser.id to updatedUser, updatedClearing.id to updatedClearing)
        val savedById =
            orderedIds.associateWith { accountId ->
                val accountToSave =
                    checkNotNull(updatedById[accountId]) {
                        "Missing updated cash account for locked id '$accountId'."
                    }
                cashAccountRepositoryPort.save(accountToSave)
            }

        return PersistedAccountPair(
            userAccount = checkNotNull(savedById[userAccountId]),
            clearingAccount = checkNotNull(savedById[clearingAccountId]),
        )
    }

    private fun recordLedgerAndEvents(
        spec: CashMutationSpec,
        persisted: PersistedAccountPair,
        money: Money,
        description: String,
    ): CachedCashOperationReceipt {
        val ledgerTransaction =
            postLedgerTransactionUseCase.post(
                PostLedgerTransactionCommand(
                    referenceType = spec.operation.referenceType,
                    referenceId = UuidV7.next(),
                    description = description,
                    entries = buildLedgerEntries(spec.operation, persisted, money),
                ),
            )
        publishCashOutboxEvent(spec, persisted.userAccount, money, ledgerTransaction)
        recordSuccessOutcome(spec, persisted.userAccount, money, ledgerTransaction.id)

        return CachedCashOperationReceipt(
            transactionId = ledgerTransaction.id.value,
            accountId = persisted.userAccount.id.value,
            operationType = spec.operation.referenceType,
            amount = money.amount,
            currency = money.currency,
            balanceAfter = persisted.userAccount.balance.amount,
            createdAt = ledgerTransaction.createdAt,
        )
    }

    private fun publishCashOutboxEvent(
        spec: CashMutationSpec,
        userAccount: CashAccount,
        money: Money,
        ledgerTransaction: LedgerTransaction,
    ) {
        outboxEventPublisher.publish(
            aggregateType = AGGREGATE_TYPE_CASH_ACCOUNT,
            aggregateId = userAccount.id.value,
            eventType = spec.operation.outboxEventType,
            payload =
                mapOf(
                    "transactionId" to ledgerTransaction.id.value.toString(),
                    "referenceId" to ledgerTransaction.referenceId.toString(),
                    "accountId" to userAccount.id.value.toString(),
                    "userId" to spec.userId.value.toString(),
                    "operationType" to spec.operation.referenceType.name,
                    "amount" to money.toPlainString(),
                    "currency" to money.currency,
                    "balanceAfter" to userAccount.balance.toPlainString(),
                    "occurredAt" to ledgerTransaction.createdAt.toString(),
                ),
        )
    }

    private fun recordSuccessOutcome(
        spec: CashMutationSpec,
        userAccount: CashAccount,
        money: Money,
        transactionId: LedgerTransactionId,
    ) {
        recordOutcomeMetric(spec.operation, OUTCOME_SUCCESS)
        auditLogger.logFinancialEvent(
            event = spec.operation.auditEvent,
            outcome = OUTCOME_SUCCESS,
            actorId = spec.userId.toString(),
            referenceId = transactionId.toString(),
            details =
                mapOf(
                    "accountId" to userAccount.id.toString(),
                    "amount" to money.toPlainString(),
                    "currency" to money.currency,
                    "balanceAfter" to userAccount.balance.toPlainString(),
                ),
        )
    }

    private fun buildLedgerEntries(
        operation: CashOperationType,
        persisted: PersistedAccountPair,
        money: Money,
    ): List<LedgerEntryDraft> =
        when (operation) {
            CashOperationType.DEPOSIT ->
                listOf(
                    LedgerEntryDraft(
                        accountId = persisted.clearingAccount.id,
                        entryType = LedgerEntryType.DEBIT,
                        amount = money,
                        balanceAfter = persisted.clearingAccount.balance,
                    ),
                    LedgerEntryDraft(
                        accountId = persisted.userAccount.id,
                        entryType = LedgerEntryType.CREDIT,
                        amount = money,
                        balanceAfter = persisted.userAccount.balance,
                    ),
                )

            CashOperationType.WITHDRAW ->
                listOf(
                    LedgerEntryDraft(
                        accountId = persisted.userAccount.id,
                        entryType = LedgerEntryType.DEBIT,
                        amount = money,
                        balanceAfter = persisted.userAccount.balance,
                    ),
                    LedgerEntryDraft(
                        accountId = persisted.clearingAccount.id,
                        entryType = LedgerEntryType.CREDIT,
                        amount = money,
                        balanceAfter = persisted.clearingAccount.balance,
                    ),
                )
        }

    private fun requireWithinSingleMutationLimit(money: Money) {
        if (money.amount > MAX_SINGLE_MUTATION_AMOUNT) {
            throw InvalidAmountException(
                message = "Amount must not exceed ${MAX_SINGLE_MUTATION_AMOUNT.toPlainString()} ${money.currency}.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "amount",
                            reason = "Must not exceed ${MAX_SINGLE_MUTATION_AMOUNT.toPlainString()}",
                        ),
                    ),
            )
        }
    }

    private fun normalizeDescription(
        rawDescription: String?,
        operation: CashOperationType,
        money: Money,
    ): String {
        if (rawDescription != null && rawDescription.length > MAX_DESCRIPTION_LENGTH) {
            throw ValidationException(
                message = "Description must not exceed $MAX_DESCRIPTION_LENGTH characters.",
                details =
                    listOf(
                        ErrorDetail(
                            field = "description",
                            reason = "Length must be at most $MAX_DESCRIPTION_LENGTH characters",
                        ),
                    ),
            )
        }
        return rawDescription?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${operation.defaultDescriptionPrefix} ($money)"
    }

    private fun recordOutcomeMetric(
        operation: CashOperationType,
        outcome: String,
    ) {
        when (operation) {
            CashOperationType.DEPOSIT -> fintechMetrics.recordDeposit(outcome)
            CashOperationType.WITHDRAW -> fintechMetrics.recordWithdrawal(outcome)
        }
    }

    private fun toTransactionResult(
        receipt: CachedCashOperationReceipt,
        replayed: Boolean,
    ): CashTransactionResult =
        CashTransactionResult(
            transactionId = LedgerTransactionId(receipt.transactionId),
            accountId = AccountId(receipt.accountId),
            operationType = receipt.operationType,
            amount = Money.of(receipt.amount, receipt.currency),
            balanceAfter = Money.of(receipt.balanceAfter, receipt.currency),
            createdAt = receipt.createdAt,
            replayed = replayed,
        )

    private enum class CashOperationType(
        val operationName: String,
        val referenceType: LedgerReferenceType,
        val outboxEventType: String,
        val auditEvent: String,
        val defaultDescriptionPrefix: String,
    ) {
        DEPOSIT(
            operationName = "cash_deposit",
            referenceType = LedgerReferenceType.DEPOSIT,
            outboxEventType = "DepositCompleted",
            auditEvent = "CASH_DEPOSIT",
            defaultDescriptionPrefix = "Cash deposit",
        ),
        WITHDRAW(
            operationName = "cash_withdraw",
            referenceType = LedgerReferenceType.WITHDRAW,
            outboxEventType = "WithdrawalCompleted",
            auditEvent = "CASH_WITHDRAWAL",
            defaultDescriptionPrefix = "Cash withdrawal",
        ),
    }

    private data class CashMutationSpec(
        val userId: UserId,
        val amount: BigDecimal,
        val currency: String,
        val idempotencyKey: String?,
        val description: String?,
        val operation: CashOperationType,
    )

    private data class PersistedAccountPair(
        val userAccount: CashAccount,
        val clearingAccount: CashAccount,
    )

    internal data class CashIdempotencyPayload(
        val operation: String,
        val amount: String,
        val currency: String,
    )

    internal data class CachedCashOperationReceipt(
        val transactionId: UUID,
        val accountId: UUID,
        val operationType: LedgerReferenceType,
        val amount: BigDecimal,
        val currency: String,
        val balanceAfter: BigDecimal,
        val createdAt: Instant,
    )

    companion object {
        val MAX_SINGLE_MUTATION_AMOUNT: BigDecimal = BigDecimal("10000000.0000")
        private const val HTTP_OK = 200
        private const val MAX_DESCRIPTION_LENGTH = 500
        private const val AGGREGATE_TYPE_CASH_ACCOUNT = "CASH_ACCOUNT"
        private const val OUTCOME_SUCCESS = "success"
        private const val OUTCOME_FAILURE = "failure"
    }
}
