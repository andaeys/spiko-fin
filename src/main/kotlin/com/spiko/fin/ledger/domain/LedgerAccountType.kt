package com.spiko.fin.ledger.domain

/**
 * Classification of cash accounts participating in double-entry ledger postings.
 */
enum class LedgerAccountType(
    val isSystemAccount: Boolean,
    val allowsNegativeBalance: Boolean,
) {
    USER_CASH(isSystemAccount = false, allowsNegativeBalance = false),
    SYSTEM_CASH_CLEARING(isSystemAccount = true, allowsNegativeBalance = true),
    SYSTEM_INVESTMENT_POOL(isSystemAccount = true, allowsNegativeBalance = true),
    SYSTEM_FEE_REVENUE(isSystemAccount = true, allowsNegativeBalance = true),
}
