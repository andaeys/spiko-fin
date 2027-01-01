package com.spiko.fin.order.domain

/**
 * Lifecycle state of an investment order persisted in `investment_orders`.
 */
enum class OrderStatus {
    EXECUTED,
    REJECTED,
}
