package com.spiko.fin.integration

import com.spiko.fin.shared.domain.UuidV7
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.UUID

@DisplayName("Phase 3 Database Ledger Immutability Trigger Integration Tests")
class LedgerImmutabilityTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Test
    fun `direct UPDATE on ledger_transactions throws DataAccessException from prevent_ledger_mutation trigger`() {
        val (transactionId, _) = insertLedgerPair()

        assertLedgerMutationRejected {
            jdbcTemplate.update(
                "UPDATE ledger_transactions SET description = ? WHERE id = ?",
                "Tampered description",
                transactionId,
            )
        }

        val description =
            jdbcTemplate.queryForObject(
                "SELECT description FROM ledger_transactions WHERE id = ?",
                String::class.java,
                transactionId,
            )
        assertThat(description).isEqualTo(TEST_DESCRIPTION)
    }

    @Test
    fun `direct DELETE on ledger_transactions throws DataAccessException from prevent_ledger_mutation trigger`() {
        val (transactionId, _) = insertLedgerPair()

        assertLedgerMutationRejected {
            jdbcTemplate.update("DELETE FROM ledger_transactions WHERE id = ?", transactionId)
        }

        val count =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_transactions WHERE id = ?",
                Int::class.java,
                transactionId,
            )
        assertThat(count).isEqualTo(1)
    }

    @Test
    fun `direct UPDATE on ledger_entries throws DataAccessException from prevent_ledger_mutation trigger`() {
        val (_, entryId) = insertLedgerPair()

        assertLedgerMutationRejected {
            jdbcTemplate.update(
                "UPDATE ledger_entries SET amount = ? WHERE id = ?",
                BigDecimal("9999.0000"),
                entryId,
            )
        }

        val amount =
            jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE id = ?",
                BigDecimal::class.java,
                entryId,
            )
        assertThat(amount).isEqualByComparingTo(TEST_AMOUNT)
    }

    @Test
    fun `direct DELETE on ledger_entries throws DataAccessException from prevent_ledger_mutation trigger`() {
        val (_, entryId) = insertLedgerPair()

        assertLedgerMutationRejected {
            jdbcTemplate.update("DELETE FROM ledger_entries WHERE id = ?", entryId)
        }

        val count =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE id = ?",
                Int::class.java,
                entryId,
            )
        assertThat(count).isEqualTo(1)
    }

    private fun insertLedgerPair(): Pair<UUID, UUID> {
        val transactionId = UuidV7.next()
        val debitEntryId = UuidV7.next()
        val creditEntryId = UuidV7.next()
        val referenceId = UuidV7.next()

        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO ledger_transactions (id, reference_type, reference_id, description)
                VALUES (?, ?, ?, ?)
                """.trimIndent(),
                transactionId,
                "DEPOSIT",
                referenceId,
                TEST_DESCRIPTION,
            )
            insertLedgerEntry(
                entryId = debitEntryId,
                transactionId = transactionId,
                entryType = "DEBIT",
                balanceAfter = ZERO_AMOUNT,
            )
            insertLedgerEntry(
                entryId = creditEntryId,
                transactionId = transactionId,
                entryType = "CREDIT",
                balanceAfter = TEST_AMOUNT,
            )
        }

        return transactionId to creditEntryId
    }

    private fun insertLedgerEntry(
        entryId: UUID,
        transactionId: UUID,
        entryType: String,
        balanceAfter: BigDecimal,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO ledger_entries (
                id,
                transaction_id,
                account_id,
                entry_type,
                amount,
                currency,
                balance_after
            )
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            entryId,
            transactionId,
            SYSTEM_CASH_CLEARING_ACCOUNT_ID,
            entryType,
            TEST_AMOUNT,
            "USD",
            balanceAfter,
        )
    }

    private fun assertLedgerMutationRejected(action: () -> Unit) {
        assertThatThrownBy { action() }
            .isInstanceOf(DataAccessException::class.java)
            .rootCause()
            .hasMessageContaining("prevent_ledger_mutation")
            .hasMessageContaining("append-only")
            .hasMessageContaining("prohibited")
    }

    companion object {
        private val SYSTEM_CASH_CLEARING_ACCOUNT_ID: UUID =
            UUID.fromString("00000000-0000-7000-8000-000000000001")
        private val TEST_AMOUNT = BigDecimal("250.0000")
        private val ZERO_AMOUNT = BigDecimal("0.0000")
        private const val TEST_DESCRIPTION = "Immutability trigger integration test"
    }
}
