package com.spiko.fin.shared.observability

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Centralized Micrometer business and operational metrics for spiko-fin.
 * Uses strictly bounded low-cardinality tags to prevent Prometheus series explosion.
 */
@Component
class FintechMetrics(
    private val meterRegistry: MeterRegistry,
) {
    private val reconciliationFailuresCounter: Counter =
        Counter
            .builder(METRIC_RECONCILIATION_FAILURES)
            .description("Total number of ledger reconciliation drift failures detected")
            .register(meterRegistry)

    fun recordOrder(
        side: String,
        productType: String,
        outcome: String,
        volumeUsd: BigDecimal? = null,
    ) {
        meterRegistry
            .counter(
                METRIC_ORDERS_TOTAL,
                TAG_SIDE,
                side,
                TAG_PRODUCT_TYPE,
                productType,
                TAG_OUTCOME,
                outcome,
            ).increment()

        if (volumeUsd != null && volumeUsd.compareTo(BigDecimal.ZERO) > 0) {
            meterRegistry
                .counter(
                    METRIC_ORDER_VOLUME_USD,
                    TAG_SIDE,
                    side,
                    TAG_PRODUCT_TYPE,
                    productType,
                ).increment(volumeUsd.toDouble())
        }
    }

    fun recordDeposit(outcome: String) {
        meterRegistry.counter(METRIC_DEPOSITS_TOTAL, TAG_OUTCOME, outcome).increment()
    }

    fun recordWithdrawal(outcome: String) {
        meterRegistry.counter(METRIC_WITHDRAWALS_TOTAL, TAG_OUTCOME, outcome).increment()
    }

    fun recordIdempotencyReplay(operation: String) {
        meterRegistry.counter(METRIC_IDEMPOTENCY_REPLAYS, TAG_OPERATION, operation).increment()
    }

    fun recordLockContention(resource: String) {
        meterRegistry.counter(METRIC_LOCK_CONTENTION, TAG_RESOURCE, resource).increment()
    }

    fun recordRateLimitExceeded(bucket: String) {
        meterRegistry.counter(METRIC_RATE_LIMIT_EXCEEDED, TAG_BUCKET, bucket).increment()
    }

    fun recordReconciliationFailure() {
        reconciliationFailuresCounter.increment()
    }

    fun recordAuthEvent(
        action: String,
        outcome: String,
    ) {
        meterRegistry
            .counter(
                METRIC_AUTH_EVENTS_TOTAL,
                TAG_ACTION,
                action,
                TAG_OUTCOME,
                outcome,
            ).increment()
    }

    companion object {
        const val METRIC_ORDERS_TOTAL = "spiko_orders_total"
        const val METRIC_ORDER_VOLUME_USD = "spiko_order_volume_usd"
        const val METRIC_DEPOSITS_TOTAL = "spiko_deposits_total"
        const val METRIC_WITHDRAWALS_TOTAL = "spiko_withdrawals_total"
        const val METRIC_IDEMPOTENCY_REPLAYS = "spiko_idempotency_replays_total"
        const val METRIC_LOCK_CONTENTION = "spiko_lock_contention_total"
        const val METRIC_RATE_LIMIT_EXCEEDED = "spiko_rate_limit_exceeded_total"
        const val METRIC_RECONCILIATION_FAILURES = "spiko_reconciliation_failures_total"
        const val METRIC_AUTH_EVENTS_TOTAL = "spiko_auth_events_total"

        private const val TAG_SIDE = "side"
        private const val TAG_PRODUCT_TYPE = "product_type"
        private const val TAG_OUTCOME = "outcome"
        private const val TAG_OPERATION = "operation"
        private const val TAG_RESOURCE = "resource"
        private const val TAG_BUCKET = "bucket"
        private const val TAG_ACTION = "action"
    }
}
