package com.spiko.fin.shared.persistence

import java.sql.SQLException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Walks the Throwable cause chain using standard JDK [SQLException] (without importing any
 * database driver classes) to extract the first non-blank SQLState code.
 */
object SqlStateExtractor {
    const val SQLSTATE_UNIQUE_VIOLATION = "23505"
    const val SQLSTATE_NUMERIC_VALUE_OUT_OF_RANGE = "22003"
    const val SQLSTATE_NOT_NULL_VIOLATION = "23502"
    const val SQLSTATE_FOREIGN_KEY_VIOLATION = "23503"
    const val SQLSTATE_CHECK_VIOLATION = "23514"
    private const val MAX_CAUSE_DEPTH = 16

    fun findSqlState(root: Throwable): String? {
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = root
        while (current != null && visited.add(current) && visited.size <= MAX_CAUSE_DEPTH) {
            if (current is SQLException && !current.sqlState.isNullOrBlank()) {
                return current.sqlState
            }
            current = current.cause
        }
        return null
    }
}
