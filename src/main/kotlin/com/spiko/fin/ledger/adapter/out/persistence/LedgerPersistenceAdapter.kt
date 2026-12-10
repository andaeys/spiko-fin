package com.spiko.fin.ledger.adapter.out.persistence

import com.spiko.fin.ledger.application.port.`in`.LedgerEntryPage
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntryDetail
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.ledger.domain.TransactionImbalance
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * PostgreSQL persistence adapter for append-only double-entry ledger storage,
 * paginated investor ledger queries, and system-wide reconciliation aggregates.
 */
@Component
class LedgerPersistenceAdapter(
    private val ledgerTransactionJpaRepository: LedgerTransactionJpaRepository,
    private val ledgerEntryJpaRepository: LedgerEntryJpaRepository,
    private val entityManager: EntityManager,
) : LedgerRepositoryPort {
    override fun save(transaction: LedgerTransaction): LedgerTransaction {
        // Flush parent transaction first so FK-dependent entry inserts succeed under hibernate.order_inserts.
        ledgerTransactionJpaRepository.saveAndFlush(LedgerTransactionJpaEntity.fromDomain(transaction))
        ledgerEntryJpaRepository.saveAll(transaction.entries.map { LedgerEntryJpaEntity.fromDomain(it) })
        return transaction
    }

    override fun findUserLedgerEntries(
        userId: UserId,
        currency: String,
        page: Int,
        size: Int,
    ): LedgerEntryPage {
        val totalElements =
            toLong(
                entityManager
                    .createNativeQuery(SQL_COUNT_USER_ENTRIES)
                    .setParameter("userId", userId.value)
                    .setParameter("currency", currency)
                    .singleResult,
            )

        if (totalElements == 0L) {
            return LedgerEntryPage(
                items = emptyList(),
                page = page,
                size = size,
                totalElements = 0L,
                totalPages = 0,
                hasNext = false,
                hasPrevious = page > 0,
            )
        }

        val offset = page.toLong() * size.toLong()
        val rows =
            entityManager
                .createNativeQuery(SQL_FIND_USER_ENTRIES)
                .setParameter("userId", userId.value)
                .setParameter("currency", currency)
                .setParameter("limit", size)
                .setParameter("offset", offset)
                .resultList

        val items = rows.map { toLedgerEntryDetail(toObjectArray(it)) }
        val totalPages = ((totalElements + size - 1) / size).toInt()
        return LedgerEntryPage(
            items = items,
            page = page,
            size = size,
            totalElements = totalElements,
            totalPages = totalPages,
            hasNext = page + 1 < totalPages,
            hasPrevious = page > 0,
        )
    }

    override fun countTransactions(): Long = ledgerTransactionJpaRepository.count()

    override fun countAccounts(): Long = toLong(entityManager.createNativeQuery(SQL_COUNT_ACCOUNTS).singleResult)

    override fun findUnbalancedTransactions(): List<TransactionImbalance> =
        entityManager
            .createNativeQuery(SQL_FIND_UNBALANCED_TRANSACTIONS)
            .resultList
            .map { toTransactionImbalance(toObjectArray(it)) }

    override fun findAccountBalanceDiscrepancies(): List<AccountBalanceDiscrepancy> =
        entityManager
            .createNativeQuery(SQL_FIND_ACCOUNT_BALANCE_DISCREPANCIES)
            .resultList
            .map { toAccountBalanceDiscrepancy(toObjectArray(it)) }

    private fun toLedgerEntryDetail(row: Array<*>): LedgerEntryDetail {
        val currency = toStringValue(row[COL_ENTRY_CURRENCY])
        return LedgerEntryDetail(
            entryId = toUuid(row[0]),
            transactionId = LedgerTransactionId(toUuid(row[1])),
            accountId = AccountId(toUuid(row[2])),
            referenceType = LedgerReferenceType.valueOf(toStringValue(row[COL_ENTRY_REFERENCE_TYPE])),
            referenceId = toUuid(row[COL_ENTRY_REFERENCE_ID]),
            description = toStringValue(row[COL_ENTRY_DESCRIPTION]),
            entryType = LedgerEntryType.valueOf(toStringValue(row[COL_ENTRY_TYPE])),
            amount = Money.of(toBigDecimal(row[COL_ENTRY_AMOUNT]), currency),
            balanceAfter = Money.of(toBigDecimal(row[COL_ENTRY_BALANCE_AFTER]), currency),
            createdAt = toInstant(row[COL_ENTRY_CREATED_AT]),
        )
    }

    private fun toTransactionImbalance(row: Array<*>): TransactionImbalance {
        val currency = toStringValue(row[1])
        val totalDebits = Money.of(toBigDecimal(row[2]), currency)
        val totalCredits = Money.of(toBigDecimal(row[COL_IMBALANCE_CREDITS]), currency)
        val discrepancy = Money.of(totalDebits.amount.subtract(totalCredits.amount).abs(), currency)
        return TransactionImbalance(
            transactionId = LedgerTransactionId(toUuid(row[0])),
            currency = currency,
            totalDebits = totalDebits,
            totalCredits = totalCredits,
            discrepancy = discrepancy,
        )
    }

    private fun toAccountBalanceDiscrepancy(row: Array<*>): AccountBalanceDiscrepancy {
        val currency = toStringValue(row[2])
        val recordedBalance = Money.of(toBigDecimal(row[COL_DISCREPANCY_RECORDED]), currency)
        val ledgerBalance = Money.of(toBigDecimal(row[COL_DISCREPANCY_LEDGER]), currency)
        val discrepancy = Money.of(recordedBalance.amount.subtract(ledgerBalance.amount).abs(), currency)
        return AccountBalanceDiscrepancy(
            accountId = AccountId(toUuid(row[0])),
            accountType = LedgerAccountType.valueOf(toStringValue(row[1])),
            currency = currency,
            recordedBalance = recordedBalance,
            ledgerBalance = ledgerBalance,
            discrepancy = discrepancy,
        )
    }

    private fun toObjectArray(row: Any?): Array<*> =
        row as? Array<*> ?: error("Expected native query row Array<*>, got ${row?.javaClass?.name}")

    private fun toUuid(value: Any?): UUID =
        when (value) {
            is UUID -> value
            is String -> UUID.fromString(value)
            else -> error("Unsupported UUID value type: ${value?.javaClass?.name}")
        }

    private fun toBigDecimal(value: Any?): BigDecimal =
        when (value) {
            is BigDecimal -> value
            is Number -> BigDecimal(value.toString())
            is String -> BigDecimal(value)
            else -> error("Unsupported BigDecimal value type: ${value?.javaClass?.name}")
        }

    private fun toInstant(value: Any?): Instant =
        when (value) {
            is Instant -> value
            is OffsetDateTime -> value.toInstant()
            is Timestamp -> value.toInstant()
            is String -> Instant.parse(value)
            else -> error("Unsupported timestamp value type: ${value?.javaClass?.name}")
        }

    private fun toLong(value: Any?): Long =
        when (value) {
            is Number -> value.toLong()
            is String -> value.toLong()
            else -> error("Unsupported numeric count value type: ${value?.javaClass?.name}")
        }

    private fun toStringValue(value: Any?): String =
        value?.toString() ?: error("Expected non-null string column in native query result")

    companion object {
        private const val COL_ENTRY_REFERENCE_TYPE = 3
        private const val COL_ENTRY_REFERENCE_ID = 4
        private const val COL_ENTRY_DESCRIPTION = 5
        private const val COL_ENTRY_TYPE = 6
        private const val COL_ENTRY_AMOUNT = 7
        private const val COL_ENTRY_CURRENCY = 8
        private const val COL_ENTRY_BALANCE_AFTER = 9
        private const val COL_ENTRY_CREATED_AT = 10

        private const val COL_IMBALANCE_CREDITS = 3
        private const val COL_DISCREPANCY_RECORDED = 3
        private const val COL_DISCREPANCY_LEDGER = 4

        private const val SQL_COUNT_USER_ENTRIES = """
            SELECT COUNT(*)
            FROM ledger_entries le
            INNER JOIN ledger_transactions lt ON lt.id = le.transaction_id
            INNER JOIN cash_accounts ca ON ca.id = le.account_id
            WHERE ca.user_id = :userId
              AND ca.account_type = 'USER_CASH'
              AND ca.currency = :currency
        """

        private const val SQL_FIND_USER_ENTRIES = """
            SELECT
                le.id,
                le.transaction_id,
                le.account_id,
                lt.reference_type,
                lt.reference_id,
                lt.description,
                le.entry_type,
                le.amount,
                le.currency,
                le.balance_after,
                le.created_at
            FROM ledger_entries le
            INNER JOIN ledger_transactions lt ON lt.id = le.transaction_id
            INNER JOIN cash_accounts ca ON ca.id = le.account_id
            WHERE ca.user_id = :userId
              AND ca.account_type = 'USER_CASH'
              AND ca.currency = :currency
            ORDER BY le.created_at DESC, le.id DESC
            LIMIT :limit OFFSET :offset
        """

        private const val SQL_COUNT_ACCOUNTS = "SELECT COUNT(*) FROM cash_accounts"

        private const val SQL_FIND_UNBALANCED_TRANSACTIONS = """
            SELECT
                lt.id AS transaction_id,
                COALESCE(le.currency, 'USD') AS currency,
                COALESCE(SUM(CASE WHEN le.entry_type = 'DEBIT' THEN le.amount ELSE 0 END), 0) AS total_debits,
                COALESCE(SUM(CASE WHEN le.entry_type = 'CREDIT' THEN le.amount ELSE 0 END), 0) AS total_credits
            FROM ledger_transactions lt
            LEFT JOIN ledger_entries le ON le.transaction_id = lt.id
            GROUP BY lt.id, le.currency
            HAVING COUNT(le.id) < 2
                OR COALESCE(SUM(CASE WHEN le.entry_type = 'DEBIT' THEN le.amount ELSE 0 END), 0)
                    <> COALESCE(SUM(CASE WHEN le.entry_type = 'CREDIT' THEN le.amount ELSE 0 END), 0)
            ORDER BY lt.id ASC
        """

        private const val SQL_FIND_ACCOUNT_BALANCE_DISCREPANCIES = """
            SELECT
                ca.id AS account_id,
                ca.account_type AS account_type,
                ca.currency AS currency,
                ca.balance AS recorded_balance,
                COALESCE(
                    SUM(
                        CASE
                            WHEN le.entry_type = 'CREDIT' THEN le.amount
                            WHEN le.entry_type = 'DEBIT' THEN -le.amount
                            ELSE 0
                        END
                    ),
                    0
                ) AS ledger_balance
            FROM cash_accounts ca
            LEFT JOIN ledger_entries le ON le.account_id = ca.id
            GROUP BY ca.id, ca.account_type, ca.currency, ca.balance
            HAVING ca.balance <> COALESCE(
                SUM(
                    CASE
                        WHEN le.entry_type = 'CREDIT' THEN le.amount
                        WHEN le.entry_type = 'DEBIT' THEN -le.amount
                        ELSE 0
                    END
                ),
                0
            )
            ORDER BY ca.id ASC
        """
    }
}
