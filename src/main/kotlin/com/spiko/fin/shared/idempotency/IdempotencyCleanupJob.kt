package com.spiko.fin.shared.idempotency

import com.spiko.fin.shared.domain.ClockProvider
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Bounded batch cleanup job for expired rows in `idempotency_keys`.
 * Disabled by default so unit/slice tests and non-cleanup replicas do not spawn scheduler threads.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(
    name = ["spiko.idempotency.cleanup-enabled"],
    havingValue = "true",
    matchIfMissing = false,
)
class IdempotencyCleanupJob(
    private val idempotencyRepository: IdempotencyRepository,
    private val clockProvider: ClockProvider,
    @Value("\${spiko.idempotency.cleanup-batch-size:1000}")
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
) {
    private val log = KotlinLogging.logger {}

    @Scheduled(fixedDelayString = "\${spiko.idempotency.cleanup-interval-ms:3600000}")
    @Transactional(rollbackFor = [Throwable::class])
    fun purgeExpiredKeys(): Int {
        val cutoff = clockProvider.now()
        var totalDeleted = 0
        repeat(MAX_BATCHES_PER_RUN) {
            val deleted = idempotencyRepository.deleteExpiredBatch(cutoff = cutoff, batchSize = batchSize)
            totalDeleted += deleted
            if (deleted < batchSize) {
                logCleanup(totalDeleted)
                return totalDeleted
            }
        }
        logCleanup(totalDeleted)
        return totalDeleted
    }

    private fun logCleanup(totalDeleted: Int) {
        if (totalDeleted > 0) {
            log.info { "Purged $totalDeleted expired idempotency key rows." }
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 1000
        private const val MAX_BATCHES_PER_RUN = 20
    }
}
