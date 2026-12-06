package com.spiko.fin.integration

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.client.RestClient
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Shared singleton Testcontainers base class (PostgreSQL 17 + Redis 7).
 * Containers start once per JVM test run and are automatically wired via Spring Boot @ServiceConnection.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class BaseIntegrationTest protected constructor() {
    @LocalServerPort
    protected var port: Int = 0

    protected fun apiClient(): RestClient = RestClient.create("http://localhost:$port")

    companion object {
        private const val REDIS_PORT = 6379

        @JvmStatic
        @ServiceConnection
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer(
                DockerImageName.parse("postgres:17-alpine"),
            ).withDatabaseName("spiko_fin_test")
                .withUsername("spiko_test")
                .withPassword("spiko_test")

        @JvmStatic
        @ServiceConnection(name = "redis")
        val redis: GenericContainer<*> =
            GenericContainer(
                DockerImageName.parse("redis:7-alpine"),
            ).withExposedPorts(REDIS_PORT)

        init {
            postgres.start()
            redis.start()
        }
    }
}
