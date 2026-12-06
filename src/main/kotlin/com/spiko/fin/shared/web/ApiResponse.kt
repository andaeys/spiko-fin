package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.ErrorCode
import com.spiko.fin.shared.domain.ErrorDetail
import java.time.Instant

/**
 * Standard JSON envelope returned by every spiko-fin HTTP endpoint and error handler.
 */
data class ApiResponse<T>(
    val success: Boolean,
    val data: T? = null,
    val error: ApiError? = null,
    val meta: ApiMeta,
) {
    companion object {
        fun <T> ok(
            data: T,
            meta: ApiMeta,
        ): ApiResponse<T> =
            ApiResponse(
                success = true,
                data = data,
                error = null,
                meta = meta,
            )

        fun error(
            errorCode: ErrorCode,
            message: String = errorCode.defaultMessage,
            details: List<ErrorDetail> = emptyList(),
            meta: ApiMeta,
        ): ApiResponse<Nothing> =
            ApiResponse(
                success = false,
                data = null,
                error =
                    ApiError(
                        code = errorCode.name,
                        message = message,
                        retryable = errorCode.retryable,
                        details = details,
                    ),
                meta = meta,
            )
    }
}

data class ApiError(
    val code: String,
    val message: String,
    val retryable: Boolean,
    val details: List<ErrorDetail> = emptyList(),
)

data class ApiMeta(
    val timestamp: Instant,
    val requestId: String?,
    val traceId: String?,
    val pagination: PaginationMeta? = null,
)

data class PaginationMeta(
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
)
