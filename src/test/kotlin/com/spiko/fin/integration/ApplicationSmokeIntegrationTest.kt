package com.spiko.fin.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

@DisplayName("Phase 1 Application Bootstrap & Health Smoke Test")
class ApplicationSmokeIntegrationTest : BaseIntegrationTest() {
    @Test
    fun `application boots cleanly against real PostgreSQL and Redis and exposes UP health probe`() {
        val response =
            apiClient()
                .get()
                .uri("/actuator/health")
                .retrieve()
                .toEntity(String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body).contains("\"status\":\"UP\"")
    }

    @Test
    fun `unauthenticated request to non-public API fails closed with 401 or 403`() {
        val status =
            apiClient()
                .get()
                .uri("/api/v1/private-check")
                .exchange { _, res -> res.statusCode }

        assertThat(status.value()).isIn(HttpStatus.UNAUTHORIZED.value(), HttpStatus.FORBIDDEN.value())
    }
}
