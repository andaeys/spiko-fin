package com.spiko.fin.account.adapter.out.persistence

import com.spiko.fin.account.application.port.`in`.CashAccountProvisioningPort
import com.spiko.fin.account.application.port.`in`.ProvisionedCashAccount
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp

/**
 * Phase 4 thin persistence adapter implementing [CashAccountProvisioningPort] against the
 * Flyway-managed `cash_accounts` table. Replaced or backed by the full `account` service in Phase 5.
 */
@Component
class CashAccountProvisioningAdapter(
    private val clockProvider: ClockProvider,
) : CashAccountProvisioningPort {
    @PersistenceContext
    private lateinit var entityManager: EntityManager

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])
    override fun provisionUserCashAccount(
        userId: UserId,
        currency: String,
    ): ProvisionedCashAccount {
        val normalizedCurrency = Money.validateCurrency(currency)
        val zeroBalance = Money.zero(normalizedCurrency)
        val accountId = AccountId.generate()
        val now = clockProvider.now()

        // Flush pending JPA inserts (such as the newly created UserJpaEntity) before native SQL
        // so PostgreSQL sees the parent row for the cash_accounts.user_id foreign key.
        entityManager.flush()
        entityManager
            .createNativeQuery(INSERT_USER_CASH_ACCOUNT_SQL)
            .setParameter("id", accountId.value)
            .setParameter("userId", userId.value)
            .setParameter("accountType", ACCOUNT_TYPE_USER_CASH)
            .setParameter("currency", normalizedCurrency)
            .setParameter("balance", zeroBalance.amount)
            .setParameter("status", ACCOUNT_STATUS_ACTIVE)
            .setParameter("version", INITIAL_VERSION)
            .setParameter("updatedAt", Timestamp.from(now))
            .executeUpdate()

        return ProvisionedCashAccount(
            accountId = accountId,
            userId = userId,
            currency = normalizedCurrency,
            balance = zeroBalance,
        )
    }

    companion object {
        private const val ACCOUNT_TYPE_USER_CASH = "USER_CASH"
        private const val ACCOUNT_STATUS_ACTIVE = "ACTIVE"
        private const val INITIAL_VERSION = 0L

        private val INSERT_USER_CASH_ACCOUNT_SQL =
            """
            INSERT INTO cash_accounts (id, user_id, account_type, currency, balance, status, version, updated_at)
            VALUES (:id, :userId, :accountType, :currency, :balance, :status, :version, :updatedAt)
            """.trimIndent()
    }
}
