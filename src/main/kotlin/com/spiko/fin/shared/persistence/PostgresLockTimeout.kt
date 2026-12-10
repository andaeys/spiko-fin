package com.spiko.fin.shared.persistence

import jakarta.persistence.EntityManager

/**
 * Applies a transaction-scoped PostgreSQL `lock_timeout` via `SET LOCAL` so pessimistic lock
 * contention fails fast instead of stalling connection pools indefinitely.
 */
object PostgresLockTimeout {
    const val DEFAULT_LOCK_TIMEOUT_MS = 5_000L
    const val MIN_TIMEOUT_MS = 1L
    const val MAX_TIMEOUT_MS = 60_000L

    fun apply(
        entityManager: EntityManager,
        timeoutMs: Long = DEFAULT_LOCK_TIMEOUT_MS,
    ) {
        require(timeoutMs in MIN_TIMEOUT_MS..MAX_TIMEOUT_MS) {
            "Lock timeout must be between $MIN_TIMEOUT_MS and $MAX_TIMEOUT_MS ms, got $timeoutMs."
        }
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '${timeoutMs}ms'").executeUpdate()
    }
}
