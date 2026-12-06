package com.spiko.fin.shared.web

import org.springframework.data.domain.Page

/**
 * Standard paginated payload pairing result items with normalized pagination metadata.
 */
data class PageResponse<T>(
    val items: List<T>,
    val pagination: PaginationMeta,
) {
    companion object {
        fun <T : Any> from(page: Page<T>): PageResponse<T> =
            PageResponse(
                items = page.content,
                pagination =
                    PaginationMeta(
                        page = page.number,
                        size = page.size,
                        totalElements = page.totalElements,
                        totalPages = page.totalPages,
                        hasNext = page.hasNext(),
                        hasPrevious = page.hasPrevious(),
                    ),
            )
    }
}
