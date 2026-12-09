package com.spiko.fin.integration

import com.spiko.fin.account.application.port.`in`.CashAccountProvisioningPort
import com.spiko.fin.auth.application.port.out.UserRepositoryPort
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.UuidV7
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@DisplayName("Phase 4 Auth End-to-End Integration Tests (PostgreSQL 17 + Redis 7)")
class AuthFlowIntegrationTest : BaseIntegrationTest() {
    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var userRepositoryPort: UserRepositoryPort

    @Autowired
    private lateinit var cashAccountProvisioningPort: CashAccountProvisioningPort

    @Autowired
    private lateinit var stringRedisTemplate: StringRedisTemplate

    @BeforeEach
    fun resetAuthRateLimitBuckets() {
        val keys = stringRedisTemplate.keys("spiko:ratelimit:auth:*")
        if (!keys.isNullOrEmpty()) {
            stringRedisTemplate.delete(keys)
        }
    }

    @Test
    fun `register provisions Argon2id user and 0_0000 USD cash wallet, login succeeds, and duplicate returns 409`() {
        val email = "Investor-${UuidV7.next()}@Spiko.FIN"
        val password = "StrongPassword123!"

        val regJson = registerInvestor(email = email, password = password, fullName = "Ada Lovelace")
        val userId = UUID.fromString(textAt(regJson, "data", "user", "id"))
        val cashAccountId = UUID.fromString(textAt(regJson, "data", "cashAccountId"))
        val refreshToken = textAt(regJson, "data", "tokens", "refreshToken")

        assertThat(textAt(regJson, "data", "user", "email")).isEqualTo(email.lowercase())
        assertThat(textAt(regJson, "data", "currency")).isEqualTo("USD")
        assertThat(textAt(regJson, "data", "tokens", "accessToken")).isNotBlank()

        verifyPersistedRegistration(userId, cashAccountId, refreshToken)
        verifyDuplicateAndLoginFlows(email, password, userId)
    }

    @Test
    fun `refresh rotates tokens and replaying a revoked token revokes the entire token family`() {
        val regJson = registerInvestor("Rotate-${UuidV7.next()}@spiko.fin", "StrongPassword123!", "Rotation User")
        val userId = UUID.fromString(textAt(regJson, "data", "user", "id"))
        val t1 = textAt(regJson, "data", "tokens", "refreshToken")

        val (rotStatus, rotBody) = postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t1))
        assertThat(rotStatus).isEqualTo(HttpStatus.OK)
        val t2 = textAt(objectMapper.readTree(rotBody), "data", "tokens", "refreshToken")
        assertThat(t2).isNotEqualTo(t1)

        val (replayStatus, replayBody) = postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t1))
        assertThat(replayStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(replayBody), "error", "code")).isEqualTo("TOKEN_REUSE_DETECTED")

        val activeTokensLeft =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ? AND revoked = false",
                Int::class.java,
                userId,
            )
        assertThat(activeTokensLeft).isEqualTo(0)

        val (t2Status, t2Body) = postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t2))
        assertThat(t2Status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(t2Body), "error", "code")).isEqualTo("TOKEN_REUSE_DETECTED")
    }

    @Test
    fun `concurrent refresh requests on same token serialize via pessimistic lock and revoke family on race`() {
        val regJson = registerInvestor("Race-${UuidV7.next()}@spiko.fin", "StrongPassword123!", "Race User")
        val userId = UUID.fromString(textAt(regJson, "data", "user", "id"))
        val t1 = textAt(regJson, "data", "tokens", "refreshToken")

        val responses =
            runConcurrentActions(CONCURRENT_REFRESH_THREADS) {
                postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t1))
            }

        assertThat(responses.count { it.first == HttpStatus.OK }).isEqualTo(1)
        val rejections = responses.filter { it.first != HttpStatus.OK }
        assertThat(rejections).hasSize(CONCURRENT_REFRESH_THREADS - 1)
        assertThat(rejections).allSatisfy { (status, body) ->
            assertThat(status).isEqualTo(HttpStatus.UNAUTHORIZED)
            assertThat(textAt(objectMapper.readTree(body), "error", "code")).isEqualTo("TOKEN_REUSE_DETECTED")
        }

        val activeTokensLeft =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ? AND revoked = false",
                Int::class.java,
                userId,
            )
        assertThat(activeTokensLeft).isEqualTo(0)
    }

    @Test
    fun `registration transaction failure rolls back both users and cash_accounts atomically`() {
        val newUser =
            User.createInvestor(
                email = "Rollback-${UuidV7.next()}@spiko.fin",
                passwordHash = checkNotNull(passwordEncoder.encode("StrongPassword123!")),
                fullName = "Rollback User",
                now = Instant.now(),
            )

        assertThatThrownBy {
            transactionTemplate.executeWithoutResult {
                val saved = userRepositoryPort.save(newUser)
                cashAccountProvisioningPort.provisionUserCashAccount(saved.id, "USD")
                error("Simulated mid-registration failure")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        val userCount =
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Int::class.java, newUser.id.value)
        val accountCount =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM cash_accounts WHERE user_id = ?",
                Int::class.java,
                newUser.id.value,
            )
        assertThat(userCount).isEqualTo(0)
        assertThat(accountCount).isEqualTo(0)
    }

    @Test
    fun `logout denylists access token JTI in Redis and revokes refresh session`() {
        val regJson = registerInvestor("Logout-${UuidV7.next()}@spiko.fin", "StrongPassword123!", "Logout User")
        val accessToken = textAt(regJson, "data", "tokens", "accessToken")
        val refreshToken = textAt(regJson, "data", "tokens", "refreshToken")

        val (logoutStatus, logoutBody) =
            postJson(
                path = "/api/v1/auth/logout",
                payload = mapOf("refreshToken" to refreshToken),
                bearerToken = accessToken,
            )
        assertThat(logoutStatus).isEqualTo(HttpStatus.OK)
        assertThat(pathAt(objectMapper.readTree(logoutBody), "data", "loggedOut").asBoolean()).isTrue()

        val (afterLogoutStatus, afterLogoutBody) = getWithBearer("/api/v1/auth/me", accessToken)
        assertThat(afterLogoutStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(afterLogoutBody), "error", "code")).isEqualTo("UNAUTHORIZED")

        val (refreshAfterLogoutStatus, _) = postJson("/api/v1/auth/refresh", mapOf("refreshToken" to refreshToken))
        assertThat(refreshAfterLogoutStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `RBAC enforces INVESTOR, AUDITOR, and ADMIN route boundaries and rejects malformed JWT with 401`() {
        val invJson = registerInvestor("rbac-investor-${UuidV7.next()}@spiko.fin", "StrongPassword123!", "Inv")
        val investorToken = textAt(invJson, "data", "tokens", "accessToken")
        val auditorToken = seedUserAndLogin("rbac-auditor-${UuidV7.next()}@spiko.fin", "AUDITOR")
        val adminToken = seedUserAndLogin("rbac-admin-${UuidV7.next()}@spiko.fin", "ADMIN")

        val (invAdminStatus, invAdminBody) = getWithBearer("/api/v1/admin/products", investorToken)
        assertThat(invAdminStatus).isEqualTo(HttpStatus.FORBIDDEN)
        assertForbiddenEnvelope(objectMapper.readTree(invAdminBody))

        val (invReconcileStatus, _) = getWithBearer("/api/v1/admin/ledger/reconcile", investorToken)
        assertThat(invReconcileStatus).isEqualTo(HttpStatus.FORBIDDEN)

        val (audProductsStatus, _) = getWithBearer("/api/v1/admin/products", auditorToken)
        assertThat(audProductsStatus).isEqualTo(HttpStatus.FORBIDDEN)

        val (audReconcileStatus, _) = getWithBearer("/api/v1/admin/ledger/reconcile", auditorToken)
        assertThat(audReconcileStatus).isEqualTo(HttpStatus.NOT_FOUND)

        val (adminProductsStatus, _) = getWithBearer("/api/v1/admin/products", adminToken)
        assertThat(adminProductsStatus).isEqualTo(HttpStatus.NOT_FOUND)

        val (malformedStatus, malformedBody) = getWithBearer("/api/v1/auth/me", "invalid.jwt.token")
        assertThat(malformedStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        val malformedJson = objectMapper.readTree(malformedBody)
        assertThat(malformedJson.path("success").asBoolean()).isFalse()
        assertThat(textAt(malformedJson, "error", "code")).isEqualTo("UNAUTHORIZED")
    }

    private fun verifyPersistedRegistration(
        userId: UUID,
        cashAccountId: UUID,
        rawRefreshToken: String,
    ) {
        val storedHash =
            jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String::class.java, userId)
        assertThat(storedHash).startsWith("\$argon2id\$")

        val accountRow =
            jdbcTemplate.queryForMap(
                "SELECT user_id, account_type, currency, balance, status FROM cash_accounts WHERE id = ?",
                cashAccountId,
            )
        assertThat(accountRow["user_id"]).isEqualTo(userId)
        assertThat(accountRow["account_type"]).isEqualTo("USER_CASH")
        assertThat(accountRow["currency"]).isEqualTo("USD")
        assertThat((accountRow["balance"] as BigDecimal)).isEqualByComparingTo(BigDecimal("0.0000"))
        assertThat(accountRow["status"]).isEqualTo("ACTIVE")

        val storedTokenHash =
            jdbcTemplate.queryForObject(
                "SELECT token_hash FROM refresh_tokens WHERE user_id = ?",
                String::class.java,
                userId,
            )
        assertThat(storedTokenHash).hasSize(64).isNotEqualTo(rawRefreshToken)
    }

    private fun verifyDuplicateAndLoginFlows(
        email: String,
        password: String,
        userId: UUID,
    ) {
        val (dupStatus, dupBody) =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email.uppercase(), "password" to password, "fullName" to "Ada Clone"),
            )
        assertThat(dupStatus).isEqualTo(HttpStatus.CONFLICT)
        assertThat(textAt(objectMapper.readTree(dupBody), "error", "code")).isEqualTo("RESOURCE_ALREADY_EXISTS")

        val (loginStatus, loginBody) =
            postJson(
                path = "/api/v1/auth/login",
                payload = mapOf("email" to email.uppercase(), "password" to password),
            )
        assertThat(loginStatus).isEqualTo(HttpStatus.OK)
        val loginAccessToken = textAt(objectMapper.readTree(loginBody), "data", "tokens", "accessToken")

        val (meStatus, meBody) = getWithBearer("/api/v1/auth/me", loginAccessToken)
        assertThat(meStatus).isEqualTo(HttpStatus.OK)
        assertThat(textAt(objectMapper.readTree(meBody), "data", "id")).isEqualTo(userId.toString())

        val (badPwStatus, badPwBody) =
            postJson("/api/v1/auth/login", mapOf("email" to email, "password" to "WrongPassword123!"))
        val (unknownStatus, unknownBody) =
            postJson(
                path = "/api/v1/auth/login",
                payload = mapOf("email" to "missing-${UuidV7.next()}@spiko.fin", "password" to password),
            )
        assertThat(badPwStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(unknownStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(badPwBody), "error", "message"))
            .isEqualTo(textAt(objectMapper.readTree(unknownBody), "error", "message"))
    }

    private fun registerInvestor(
        email: String,
        password: String,
        fullName: String,
    ): JsonNode {
        val (status, body) =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email, "password" to password, "fullName" to fullName),
            )
        assertThat(status).isEqualTo(HttpStatus.CREATED)
        val json = objectMapper.readTree(body)
        assertThat(json.path("success").asBoolean()).isTrue()
        return json
    }

    private fun seedUserAndLogin(
        email: String,
        role: String,
    ): String {
        val rawPassword = "StrongPassword123!"
        val encoded = checkNotNull(passwordEncoder.encode(rawPassword))
        val userId = UuidV7.next()
        transactionTemplate.executeWithoutResult {
            jdbcTemplate.update(
                """
                INSERT INTO users (id, email, password_hash, full_name, role, status)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE')
                """.trimIndent(),
                userId,
                email.lowercase(),
                encoded,
                "Seeded $role",
                role,
            )
        }
        val (status, body) =
            postJson("/api/v1/auth/login", mapOf("email" to email, "password" to rawPassword))
        assertThat(status).isEqualTo(HttpStatus.OK)
        return textAt(objectMapper.readTree(body), "data", "tokens", "accessToken")
    }

    private fun postJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
    ): Pair<HttpStatus, String> =
        apiClient()
            .post()
            .uri(path)
            .contentType(MediaType.APPLICATION_JSON)
            .apply {
                if (bearerToken != null) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
                }
            }.body(objectMapper.writeValueAsString(payload))
            .exchange { _, res -> HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "") }

    private fun getWithBearer(
        path: String,
        bearerToken: String,
    ): Pair<HttpStatus, String> =
        apiClient()
            .get()
            .uri(path)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
            .exchange { _, res -> HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "") }

    private fun <T> runConcurrentActions(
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
                "Timed out waiting for worker threads"
            }
            startLatch.countDown()
            futures.map { it.get(FUTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun pathAt(
        root: JsonNode,
        vararg segments: String,
    ): JsonNode = segments.fold(root) { node, seg -> node.path(seg) }

    private fun textAt(
        root: JsonNode,
        vararg segments: String,
    ): String = pathAt(root, *segments).asText()

    private fun assertForbiddenEnvelope(root: JsonNode) {
        assertThat(root.path("success").asBoolean()).isFalse()
        assertThat(textAt(root, "error", "code")).isEqualTo("FORBIDDEN")
        assertThat(pathAt(root, "error", "retryable").asBoolean()).isFalse()
    }

    companion object {
        private const val CONCURRENT_REFRESH_THREADS = 5
        private const val LATCH_TIMEOUT_SECONDS = 10L
        private const val FUTURE_TIMEOUT_SECONDS = 30L
    }
}
