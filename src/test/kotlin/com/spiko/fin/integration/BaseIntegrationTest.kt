package com.spiko.fin.integration

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.client.RestClient
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

    protected fun <T> runConcurrently(
        threadCount: Int,
        action: () -> T,
    ): List<T> {
        val executor = Executors.newFixedThreadPool(threadCount)
        val readyLatch = CountDownLatch(threadCount)
        val startLatch = CountDownLatch(1)
        return try {
            val futures =
                (1..threadCount).map {
                    executor.submit(
                        Callable {
                            readyLatch.countDown()
                            check(startLatch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                                "Timed out waiting for concurrent start gate"
                            }
                            action()
                        },
                    )
                }
            check(readyLatch.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Timed out waiting for worker threads to become ready"
            }
            startLatch.countDown()
            futures.map { it.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    companion object {
        private const val REDIS_PORT = 6379
        private const val LATCH_TIMEOUT_SECONDS = 10L
        private const val FUTURE_TIMEOUT_SECONDS = 30L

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
