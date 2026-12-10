package com.spiko.fin.unit.ledger

import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntry
import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.ledger.domain.ReconciliationReport
import com.spiko.fin.ledger.domain.TransactionImbalance
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CurrencyMismatchException
import com.spiko.fin.shared.domain.InvalidAmountException
import com.spiko.fin.shared.domain.LedgerImbalanceException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

@DisplayName("LedgerTransaction Invariant & Domain Unit Tests")
class LedgerTransactionInvariantTest {
    private val fixedInstant = Instant.parse("2026-12-10T06:00:00Z")
    private val userAccount = AccountId.generate()
    private val clearingAccount = AccountId.generate()
    private val poolAccount = AccountId.generate()
    private val feeAccount = AccountId.generate()

    @Test
    fun `valid 2-leg Deposit journal satisfies double-entry balance`() {
        val depositTx =
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Cash deposit into user account",
                entries =
                    listOf(
                        draft(clearingAccount, LedgerEntryType.DEBIT, "250.00", "-250.00"),
                        draft(userAccount, LedgerEntryType.CREDIT, "250.00", "250.00"),
                    ),
                createdAt = fixedInstant,
            )

        assertThat(depositTx.currency).isEqualTo("USD")
        assertThat(depositTx.totalDebits()).isEqualTo(Money.of("250.00"))
        assertThat(depositTx.totalCredits()).isEqualTo(Money.of("250.00"))
        assertThat(depositTx.entries).hasSize(2)
        assertThat(depositTx.entries).allSatisfy { entry ->
            assertThat(entry.transactionId).isEqualTo(depositTx.id)
            assertThat(entry.createdAt).isEqualTo(fixedInstant)
        }
    }

    @Test
    fun `valid 2-leg Withdraw journal satisfies double-entry balance`() {
        val withdrawTx =
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.WITHDRAW,
                referenceId = UuidV7.next(),
                description = "Cash withdrawal from user account",
                entries =
                    listOf(
                        draft(userAccount, LedgerEntryType.DEBIT, "100.00", "150.00"),
                        draft(clearingAccount, LedgerEntryType.CREDIT, "100.00", "-150.00"),
                    ),
                createdAt = fixedInstant,
            )

        assertThat(withdrawTx.currency).isEqualTo("USD")
        assertThat(withdrawTx.totalDebits()).isEqualTo(Money.of("100.00"))
        assertThat(withdrawTx.totalCredits()).isEqualTo(Money.of("100.00"))
        assertThat(withdrawTx.entries).hasSize(2)
    }

    @Test
    fun `valid 3-leg Buy journal balances principal plus fee`() {
        val buyTx =
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.BUY,
                referenceId = UuidV7.next(),
                description = "Buy order settlement including fee",
                entries =
                    listOf(
                        draft(userAccount, LedgerEntryType.DEBIT, "100.50", "49.50"),
                        draft(poolAccount, LedgerEntryType.CREDIT, "100.00", "100.00"),
                        draft(feeAccount, LedgerEntryType.CREDIT, "0.50", "0.50"),
                    ),
                createdAt = fixedInstant,
            )

        assertThat(buyTx.totalDebits()).isEqualTo(Money.of("100.50"))
        assertThat(buyTx.totalCredits()).isEqualTo(Money.of("100.50"))
        assertThat(buyTx.entries).hasSize(3)
    }

    @Test
    fun `valid 3-leg Sell journal balances proceeds plus fee`() {
        val sellTx =
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.SELL,
                referenceId = UuidV7.next(),
                description = "Sell order proceeds net of fee",
                entries =
                    listOf(
                        draft(poolAccount, LedgerEntryType.DEBIT, "100.00", "0.00"),
                        draft(userAccount, LedgerEntryType.CREDIT, "99.50", "149.00"),
                        draft(feeAccount, LedgerEntryType.CREDIT, "0.50", "1.00"),
                    ),
                createdAt = fixedInstant,
            )

        assertThat(sellTx.totalDebits()).isEqualTo(Money.of("100.00"))
        assertThat(sellTx.totalCredits()).isEqualTo(Money.of("100.00"))
        assertThat(sellTx.entries).hasSize(3)
    }

    @Test
    fun `rejects fewer than 2 entries with LedgerImbalanceException`() {
        assertThatThrownBy {
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Empty journal",
                entries = emptyList(),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(LedgerImbalanceException::class.java)

        assertThatThrownBy {
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Single leg journal",
                entries = listOf(draft(userAccount, LedgerEntryType.CREDIT, "50.00", "50.00")),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(LedgerImbalanceException::class.java)
    }

    @Test
    fun `rejects missing opposite leg or unequal debit and credit totals with LedgerImbalanceException`() {
        assertThatThrownBy {
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "All debits journal",
                entries =
                    listOf(
                        draft(clearingAccount, LedgerEntryType.DEBIT, "50.00", "-50.00"),
                        draft(userAccount, LedgerEntryType.DEBIT, "50.00", "50.00"),
                    ),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(LedgerImbalanceException::class.java)

        assertThatThrownBy {
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Unbalanced journal",
                entries =
                    listOf(
                        draft(clearingAccount, LedgerEntryType.DEBIT, "50.00", "-50.00"),
                        draft(userAccount, LedgerEntryType.CREDIT, "49.99", "49.99"),
                    ),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(LedgerImbalanceException::class.java)
    }

    @Test
    fun `rejects non-positive amounts with InvalidAmountException`() {
        listOf(Money.zero(), Money.of("-10.00")).forEach { badAmount ->
            assertThatThrownBy {
                LedgerTransaction.create(
                    referenceType = LedgerReferenceType.DEPOSIT,
                    referenceId = UuidV7.next(),
                    description = "Non-positive amount",
                    entries =
                        listOf(
                            LedgerEntryDraft(clearingAccount, LedgerEntryType.DEBIT, badAmount, Money.zero()),
                            LedgerEntryDraft(userAccount, LedgerEntryType.CREDIT, badAmount, Money.zero()),
                        ),
                    createdAt = fixedInstant,
                )
            }.isInstanceOf(InvalidAmountException::class.java)
        }
    }

    @Test
    fun `rejects entry balanceAfter currency mismatch and cross-entry currency mismatch`() {
        assertThatThrownBy {
            LedgerEntry(
                id = UuidV7.next(),
                transactionId = LedgerTransactionId.generate(),
                accountId = userAccount,
                entryType = LedgerEntryType.CREDIT,
                amount = Money.of("10.00", "USD"),
                balanceAfter = Money.of("10.00", "EUR"),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(CurrencyMismatchException::class.java)

        assertThatThrownBy {
            LedgerTransaction.create(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Cross-currency journal",
                entries =
                    listOf(
                        draft(clearingAccount, LedgerEntryType.DEBIT, "10.00", "-10.00", "USD"),
                        draft(userAccount, LedgerEntryType.CREDIT, "10.00", "10.00", "EUR"),
                    ),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(CurrencyMismatchException::class.java)
    }

    @Test
    fun `rejects mismatched entry transactionId and invalid description`() {
        val txId = LedgerTransactionId.generate()
        val otherTxId = LedgerTransactionId.generate()
        assertThatThrownBy {
            LedgerTransaction(
                id = txId,
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Mismatched entry transactionId",
                entries =
                    listOf(
                        LedgerEntry(
                            id = UuidV7.next(),
                            transactionId = txId,
                            accountId = clearingAccount,
                            entryType = LedgerEntryType.DEBIT,
                            amount = Money.of("10.00"),
                            balanceAfter = Money.of("-10.00"),
                            createdAt = fixedInstant,
                        ),
                        LedgerEntry(
                            id = UuidV7.next(),
                            transactionId = otherTxId,
                            accountId = userAccount,
                            entryType = LedgerEntryType.CREDIT,
                            amount = Money.of("10.00"),
                            balanceAfter = Money.of("10.00"),
                            createdAt = fixedInstant,
                        ),
                    ),
                createdAt = fixedInstant,
            )
        }.isInstanceOf(LedgerImbalanceException::class.java)

        listOf("", "   ", "x".repeat(LedgerTransaction.MAX_DESCRIPTION_LENGTH + 1)).forEach { badDesc ->
            assertThatThrownBy {
                LedgerTransaction.create(
                    referenceType = LedgerReferenceType.DEPOSIT,
                    referenceId = UuidV7.next(),
                    description = badDesc,
                    entries =
                        listOf(
                            draft(clearingAccount, LedgerEntryType.DEBIT, "10.00", "-10.00"),
                            draft(userAccount, LedgerEntryType.CREDIT, "10.00", "10.00"),
                        ),
                    createdAt = fixedInstant,
                )
            }.isInstanceOf(ValidationException::class.java)
        }
    }

    @Test
    fun `ReconciliationReport computed properties reflect imbalances and account discrepancies`() {
        val cleanReport =
            ReconciliationReport(
                checkedAt = fixedInstant,
                transactionsChecked = 12L,
                accountsChecked = 5L,
                transactionImbalances = emptyList(),
                accountDiscrepancies = emptyList(),
            )
        assertThat(cleanReport.balanced).isTrue()
        assertThat(cleanReport.unbalancedTransactionsCount).isZero()
        assertThat(cleanReport.accountDiscrepanciesCount).isZero()

        val brokenReport =
            ReconciliationReport(
                checkedAt = fixedInstant,
                transactionsChecked = 12L,
                accountsChecked = 5L,
                transactionImbalances =
                    listOf(
                        TransactionImbalance(
                            transactionId = LedgerTransactionId.generate(),
                            currency = "USD",
                            totalDebits = Money.of("100.00"),
                            totalCredits = Money.of("99.00"),
                            discrepancy = Money.of("1.00"),
                        ),
                    ),
                accountDiscrepancies =
                    listOf(
                        AccountBalanceDiscrepancy(
                            accountId = userAccount,
                            accountType = LedgerAccountType.USER_CASH,
                            currency = "USD",
                            recordedBalance = Money.of("150.00"),
                            ledgerBalance = Money.of("149.00"),
                            discrepancy = Money.of("1.00"),
                        ),
                    ),
            )
        assertThat(brokenReport.balanced).isFalse()
        assertThat(brokenReport.unbalancedTransactionsCount).isEqualTo(1)
        assertThat(brokenReport.accountDiscrepanciesCount).isEqualTo(1)
    }

    private fun draft(
        accountId: AccountId,
        entryType: LedgerEntryType,
        amount: String,
        balanceAfter: String,
        currency: String = Money.DEFAULT_CURRENCY,
    ): LedgerEntryDraft =
        LedgerEntryDraft(
            accountId = accountId,
            entryType = entryType,
            amount = Money.of(amount, currency),
            balanceAfter = Money.of(balanceAfter, currency),
        )
}
