package com.spiko.fin.shared.idempotency

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.ConcurrentModificationException
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.MissingHeaderException
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import com.spiko.fin.shared.observability.FintechMetrics
import com.spiko.fin.shared.persistence.PostgresLockTimeout
import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID

/**
 * Input context for executing an idempotent financial operation.
 */
data class IdempotencyRequest(
    val userId: UUID,
    val idempotencyKey: String?,
    val operation: String,
    val requestPayload: Any?,
    val responseStatus: Int = DEFAULT_RESPONSE_STATUS,
    val ttl: Duration = DEFAULT_TTL,
) {
    companion object {
        const val DEFAULT_RESPONSE_STATUS = 200
        val DEFAULT_TTL: Duration = Duration.ofHours(24)
    }
}

/**
 * Result of an idempotent execution indicating whether the response was freshly executed or replayed.
 */
data class IdempotentResult<T>(
    val body: T,
    val responseStatus: Int,
    val replayed: Boolean,
)

/**
 * Transactional PostgreSQL-backed idempotency coordinator.
 *
 * Uses an atomic `INSERT ... ON CONFLICT DO NOTHING` claim inside the caller's ACID transaction so
 * concurrent identical requests serialize on the unique index, failed attempts roll back cleanly,
 * and successful responses are committed atomically with business state changes.
 */
@Service
class IdempotencyService(
    private val idempotencyRepository: IdempotencyRepository,
    private val requestHasher: RequestHasher,
    private val objectMapper: ObjectMapper,
    private val clockProvider: ClockProvider,
    private val fintechMetrics: FintechMetrics,
    private val entityManager: EntityManager,
) {
    private val log = KotlinLogging.logger {}

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])
    fun <T : Any> execute(
        request: IdempotencyRequest,
        responseType: Class<T>,
        block: () -> T,
    ): IdempotentResult<T> {
        val validatedKey = validateKey(request.idempotencyKey)
        val requestHash = requestHasher.hash(request.requestPayload)
        val now = clockProvider.now()
        val expiresAt = now.plus(request.ttl)
        val claimId = UuidV7.next()

        PostgresLockTimeout.apply(entityManager)
        val rowsClaimed =
            idempotencyRepository.tryClaim(
                IdempotencyClaimCommand(
                    id = claimId,
                    userId = request.userId,
                    idempotencyKey = validatedKey,
                    requestHash = requestHash,
                    createdAt = now,
                    expiresAt = expiresAt,
                ),
            )

        return if (rowsClaimed == 1) {
            executeClaimed(
                claimId = claimId,
                request = request,
                block = block,
            )
        } else {
            replayOrReject(
                request = request,
                idempotencyKey = validatedKey,
                requestHash = requestHash,
                responseType = responseType,
            )
        }
    }

    private fun <T : Any> executeClaimed(
        claimId: UUID,
        request: IdempotencyRequest,
        block: () -> T,
    ): IdempotentResult<T> {
        val result = block()
        val serializedBody = objectMapper.writeValueAsString(result)
        val claimedEntity =
            checkNotNull(idempotencyRepository.findById(claimId).orElse(null)) {
                "Claimed idempotency row '$claimId' was not found in active transaction."
            }
        claimedEntity.markCompleted(
            responseStatus = request.responseStatus,
            responseBody = serializedBody,
        )
        idempotencyRepository.save(claimedEntity)

        return IdempotentResult(
            body = result,
            responseStatus = request.responseStatus,
            replayed = false,
        )
    }

    private fun <T : Any> replayOrReject(
        request: IdempotencyRequest,
        idempotencyKey: String,
        requestHash: String,
        responseType: Class<T>,
    ): IdempotentResult<T> {
        val existing = loadExistingKey(request.userId, idempotencyKey, request.operation)
        verifyReusableKey(existing, requestHash)

        return when (existing.status) {
            IdempotencyStatus.COMPLETED -> replayCompleted(existing, request, responseType)
            IdempotencyStatus.IN_PROGRESS,
            IdempotencyStatus.FAILED,
            -> throw conflictExceptionForNonCompleted(existing.status)
        }
    }

    private fun verifyReusableKey(
        existing: IdempotencyKeyEntity,
        requestHash: String,
    ) {
        if (existing.requestHash != requestHash) {
            throw IdempotencyKeyConflictException()
        }
        if (!existing.expiresAt.isAfter(clockProvider.now())) {
            throw IdempotencyKeyConflictException(
                "Idempotency-Key has expired. Please retry with a new Idempotency-Key.",
            )
        }
    }

    private fun loadExistingKey(
        userId: UUID,
        idempotencyKey: String,
        operation: String,
    ): IdempotencyKeyEntity =
        idempotencyRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)
            ?: throw ConcurrentModificationException(
                "Idempotency key state changed concurrently for operation '$operation'. Please retry.",
            )

    private fun <T : Any> replayCompleted(
        existing: IdempotencyKeyEntity,
        request: IdempotencyRequest,
        responseType: Class<T>,
    ): IdempotentResult<T> {
        val cachedBody =
            checkNotNull(existing.responseBody) {
                "Completed idempotency entry '${existing.id}' is missing response_body."
            }
        val deserialized = objectMapper.readValue(cachedBody, responseType)
        fintechMetrics.recordIdempotencyReplay(request.operation)
        log.debug { "Replayed idempotent response for operation=${request.operation} userId=${request.userId}" }
        return IdempotentResult(
            body = deserialized,
            responseStatus = existing.responseStatus ?: request.responseStatus,
            replayed = true,
        )
    }

    private fun conflictExceptionForNonCompleted(status: IdempotencyStatus): ConcurrentModificationException =
        when (status) {
            IdempotencyStatus.IN_PROGRESS ->
                ConcurrentModificationException(
                    "A request with this Idempotency-Key is currently in progress. Please retry shortly.",
                )

            IdempotencyStatus.FAILED ->
                ConcurrentModificationException(
                    "Previous request with this Idempotency-Key failed. Please retry with a new Idempotency-Key.",
                )

            IdempotencyStatus.COMPLETED ->
                ConcurrentModificationException(
                    "Idempotency key state changed concurrently. Please retry.",
                )
        }

    companion object {
        const val HEADER_IDEMPOTENCY_KEY = "Idempotency-Key"
        const val HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed"
        const val MAX_KEY_LENGTH = 64

        fun validateKey(rawKey: String?): String {
            val normalized = rawKey?.trim()
            if (normalized.isNullOrEmpty()) {
                throw MissingHeaderException(HEADER_IDEMPOTENCY_KEY)
            }
            if (normalized.length > MAX_KEY_LENGTH) {
                throw ValidationException(
                    message = "Header '$HEADER_IDEMPOTENCY_KEY' must not exceed $MAX_KEY_LENGTH characters.",
                    details =
                        listOf(
                            ErrorDetail(
                                field = HEADER_IDEMPOTENCY_KEY,
                                reason = "Length must be at most $MAX_KEY_LENGTH characters",
                            ),
                        ),
                )
            }
            return normalized
        }
    }
}

/**
 * Reified convenience extension delegating cleanly through the Spring proxy of [IdempotencyService].
 */
inline fun <reified T : Any> IdempotencyService.execute(
    request: IdempotencyRequest,
    noinline block: () -> T,
): IdempotentResult<T> = execute(request = request, responseType = T::class.java, block = block)
