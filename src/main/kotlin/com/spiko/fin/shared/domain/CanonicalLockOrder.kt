package com.spiko.fin.shared.domain

import java.util.UUID

/**
 * Composite lock key identifying a user's portfolio holding row, ordered canonically by unsigned UUID bytes.
 */
data class HoldingLockKey(
    val userId: UserId,
    val productId: ProductId,
) : Comparable<HoldingLockKey> {
    override fun compareTo(other: HoldingLockKey): Int {
        val userComparison = CanonicalLockOrder.compareUuidsUnsigned(userId.value, other.userId.value)
        return if (userComparison != 0) {
            userComparison
        } else {
            CanonicalLockOrder.compareUuidsUnsigned(productId.value, other.productId.value)
        }
    }
}

/**
 * Container holding locked account and holding resources acquired in canonical deadlock-free order.
 */
data class CanonicalLockedResources<A, H>(
    val accounts: Map<AccountId, A>,
    val holdings: Map<HoldingLockKey, H>,
)

/**
 * Deadlock-prevention lock ordering utility matching PostgreSQL `ORDER BY uuid ASC` (unsigned 128-bit comparison).
 */
object CanonicalLockOrder {
    /**
     * Compares two [UUID] values using unsigned 64-bit MSB then unsigned 64-bit LSB,
     * matching PostgreSQL's native `uuid` B-tree ordering.
     */
    fun compareUuidsUnsigned(
        a: UUID,
        b: UUID,
    ): Int {
        val msbComparison = java.lang.Long.compareUnsigned(a.mostSignificantBits, b.mostSignificantBits)
        return if (msbComparison != 0) {
            msbComparison
        } else {
            java.lang.Long.compareUnsigned(a.leastSignificantBits, b.leastSignificantBits)
        }
    }

    /**
     * Returns deduplicated [AccountId] values sorted ascending by unsigned UUID byte order.
     */
    fun orderAccountIds(accountIds: Collection<AccountId>): List<AccountId> =
        accountIds.distinct().sortedWith { left, right -> compareUuidsUnsigned(left.value, right.value) }

    /**
     * Returns deduplicated [HoldingLockKey] values sorted ascending by [HoldingLockKey.compareTo].
     */
    fun orderHoldingKeys(holdingKeys: Collection<HoldingLockKey>): List<HoldingLockKey> =
        holdingKeys.distinct().sorted()

    /**
     * Acquires locks on [accountIds] in canonical ascending order without duplicating lock requests.
     */
    fun <A> lockAccountsInOrder(
        accountIds: Collection<AccountId>,
        acquireAccountLock: (AccountId) -> A,
    ): Map<AccountId, A> = orderAccountIds(accountIds).associateWith(acquireAccountLock)

    /**
     * Acquires account locks in canonical order (Step 1) before acquiring holding locks in canonical order (Step 2).
     */
    fun <A, H> lockAccountsThenHoldings(
        accountIds: Collection<AccountId>,
        holdingKeys: Collection<HoldingLockKey>,
        acquireAccountLock: (AccountId) -> A,
        acquireHoldingLock: (HoldingLockKey) -> H,
    ): CanonicalLockedResources<A, H> {
        val lockedAccounts = lockAccountsInOrder(accountIds, acquireAccountLock)
        val lockedHoldings = orderHoldingKeys(holdingKeys).associateWith(acquireHoldingLock)
        return CanonicalLockedResources(accounts = lockedAccounts, holdings = lockedHoldings)
    }
}
