package com.spiko.fin.ledger.domain

/**
 * Business operation category that originated a balanced ledger transaction.
 */
enum class LedgerReferenceType {
    DEPOSIT,
    WITHDRAW,
    BUY,
    SELL,
}
