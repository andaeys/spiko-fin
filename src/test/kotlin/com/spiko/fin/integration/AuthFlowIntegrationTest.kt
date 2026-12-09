package com.spiko.fin.integration

import com.spiko.fin.shared.domain.UuidV7
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.math.BigDecimal
import java.util.UUID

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

    @Test
    fun `register provisions Argon2id user and 0_0000 USD cash wallet, login succeeds, and duplicate returns 409`() {
        val email = "Investor-${UuidV7.next()}@Spiko.FIN"
        val password = "StrongPassword123!"
        val clientIp = "10.10.1.1"

        val regJson =
            registerInvestor(
                email = email,
                password = password,
                fullName = "Ada Lovelace",
                clientIp = clientIp,
            )
        val userId = UUID.fromString(textAt(regJson, "data", "user", "id"))
        val cashAccountId = UUID.fromString(textAt(regJson, "data", "cashAccountId"))
        val refreshToken = textAt(regJson, "data", "tokens", "refreshToken")

        assertThat(textAt(regJson, "data", "user", "email")).isEqualTo(email.lowercase())
        assertThat(textAt(regJson, "data", "currency")).isEqualTo("USD")
        assertThat(textAt(regJson, "data", "tokens", "accessToken")).isNotBlank()

        verifyPersistedRegistration(userId, cashAccountId, refreshToken)
        verifyDuplicateAndLoginFlows(email, password, userId, clientIp)
    }

    @Test
    fun `refresh rotates tokens and replaying a revoked token revokes the entire token family`() {
        val email = "Rotate-${UuidV7.next()}@spiko.fin"
        val clientIp = "10.10.1.2"
        val regJson = registerInvestor(email, "StrongPassword123!", "Rotation User", clientIp)
        val userId = UUID.fromString(textAt(regJson, "data", "user", "id"))
        val t1 = textAt(regJson, "data", "tokens", "refreshToken")

        val (rotStatus, rotBody) =
            postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t1), clientIp = clientIp)
        assertThat(rotStatus).isEqualTo(HttpStatus.OK)
        val t2 = textAt(objectMapper.readTree(rotBody), "data", "tokens", "refreshToken")
        assertThat(t2).isNotEqualTo(t1)

        val (replayStatus, replayBody) =
            postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t1), clientIp = clientIp)
        assertThat(replayStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(replayBody), "error", "code")).isEqualTo("TOKEN_REUSE_DETECTED")

        val activeTokensLeft =
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ? AND revoked = false",
                Int::class.java,
                userId,
            )
        assertThat(activeTokensLeft).isEqualTo(0)

        val (t2Status, t2Body) =
            postJson("/api/v1/auth/refresh", mapOf("refreshToken" to t2), clientIp = clientIp)
        assertThat(t2Status).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(t2Body), "error", "code")).isEqualTo("TOKEN_REUSE_DETECTED")
    }

    @Test
    fun `logout denylists access token JTI in Redis and revokes refresh session`() {
        val email = "Logout-${UuidV7.next()}@spiko.fin"
        val clientIp = "10.10.1.3"
        val regJson = registerInvestor(email, "StrongPassword123!", "Logout User", clientIp)
        val accessToken = textAt(regJson, "data", "tokens", "accessToken")
        val refreshToken = textAt(regJson, "data", "tokens", "refreshToken")

        val (logoutStatus, logoutBody) =
            postJson(
                path = "/api/v1/auth/logout",
                payload = mapOf("refreshToken" to refreshToken),
                bearerToken = accessToken,
                clientIp = clientIp,
            )
        assertThat(logoutStatus).isEqualTo(HttpStatus.OK)
        assertThat(pathAt(objectMapper.readTree(logoutBody), "data", "loggedOut").asBoolean()).isTrue()

        val (afterLogoutStatus, afterLogoutBody) = getWithBearer("/api/v1/auth/me", accessToken, clientIp)
        assertThat(afterLogoutStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
        assertThat(textAt(objectMapper.readTree(afterLogoutBody), "error", "code")).isEqualTo("UNAUTHORIZED")

        val (refreshAfterLogoutStatus, _) =
            postJson("/api/v1/auth/refresh", mapOf("refreshToken" to refreshToken), clientIp = clientIp)
        assertThat(refreshAfterLogoutStatus).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `RBAC enforces INVESTOR, AUDITOR, and ADMIN route boundaries with unified 403 ApiResponse`() {
        val invJson =
            registerInvestor(
                email = "rbac-investor-${UuidV7.next()}@spiko.fin",
                password = "StrongPassword123!",
                fullName = "Inv",
                clientIp = "10.10.1.4",
            )
        val investorToken = textAt(invJson, "data", "tokens", "accessToken")
        val auditorToken = seedUserAndLogin("rbac-auditor-${UuidV7.next()}@spiko.fin", "AUDITOR", "10.10.1.5")
        val adminToken = seedUserAndLogin("rbac-admin-${UuidV7.next()}@spiko.fin", "ADMIN", "10.10.1.6")

        val (invAdminStatus, invAdminBody) = getWithBearer("/api/v1/admin/products", investorToken, "10.10.1.4")
        assertThat(invAdminStatus).isEqualTo(HttpStatus.FORBIDDEN)
        assertForbiddenEnvelope(objectMapper.readTree(invAdminBody))

        val (invReconcileStatus, _) = getWithBearer("/api/v1/admin/ledger/reconcile", investorToken, "10.10.1.4")
        assertThat(invReconcileStatus).isEqualTo(HttpStatus.FORBIDDEN)

        val (audProductsStatus, _) = getWithBearer("/api/v1/admin/products", auditorToken, "10.10.1.5")
        assertThat(audProductsStatus).isEqualTo(HttpStatus.FORBIDDEN)

        val (audReconcileStatus, _) = getWithBearer("/api/v1/admin/ledger/reconcile", auditorToken, "10.10.1.5")
        assertThat(audReconcileStatus).isEqualTo(HttpStatus.NOT_FOUND)

        val (adminProductsStatus, _) = getWithBearer("/api/v1/admin/products", adminToken, "10.10.1.6")
        assertThat(adminProductsStatus).isEqualTo(HttpStatus.NOT_FOUND)

        val (malformedStatus, malformedBody) = getWithBearer("/api/v1/auth/me", "invalid.jwt.token", "10.10.1.7")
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
        clientIp: String,
    ) {
        val (dupStatus, dupBody) =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email.uppercase(), "password" to password, "fullName" to "Ada Clone"),
                clientIp = clientIp,
            )
        assertThat(dupStatus).isEqualTo(HttpStatus.CONFLICT)
        assertThat(textAt(objectMapper.readTree(dupBody), "error", "code")).isEqualTo("RESOURCE_ALREADY_EXISTS")

        val (loginStatus, loginBody) =
            postJson(
                path = "/api/v1/auth/login",
                payload = mapOf("email" to email.uppercase(), "password" to password),
                clientIp = clientIp,
            )
        assertThat(loginStatus).isEqualTo(HttpStatus.OK)
        val loginAccessToken = textAt(objectMapper.readTree(loginBody), "data", "tokens", "accessToken")

        val (meStatus, meBody) = getWithBearer("/api/v1/auth/me", loginAccessToken, clientIp)
        assertThat(meStatus).isEqualTo(HttpStatus.OK)
        assertThat(textAt(objectMapper.readTree(meBody), "data", "id")).isEqualTo(userId.toString())

        val (badPwStatus, badPwBody) =
            postJson(
                path = "/api/v1/auth/login",
                payload = mapOf("email" to email, "password" to "WrongPassword123!"),
                clientIp = clientIp,
            )
        val (unknownStatus, unknownBody) =
            postJson(
                "/api/v1/auth/login",
                mapOf("email" to "missing-${UuidV7.next()}@spiko.fin", "password" to password),
                clientIp = clientIp,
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
        clientIp: String,
    ): JsonNode {
        val (status, body) =
            postJson(
                path = "/api/v1/auth/register",
                payload = mapOf("email" to email, "password" to password, "fullName" to fullName),
                clientIp = clientIp,
            )
        assertThat(status).isEqualTo(HttpStatus.CREATED)
        val json = objectMapper.readTree(body)
        assertThat(json.path("success").asBoolean()).isTrue()
        return json
    }

    private fun seedUserAndLogin(
        email: String,
        role: String,
        clientIp: String,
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
            postJson(
                path = "/api/v1/auth/login",
                payload = mapOf("email" to email, "password" to rawPassword),
                clientIp = clientIp,
            )
        assertThat(status).isEqualTo(HttpStatus.OK)
        return textAt(objectMapper.readTree(body), "data", "tokens", "accessToken")
    }

    private fun postJson(
        path: String,
        payload: Any,
        bearerToken: String? = null,
        clientIp: String = "10.10.1.99",
    ): Pair<HttpStatus, String> =
        apiClient()
            .post()
            .uri(path)
            .contentType(MediaType.APPLICATION_JSON)
            .header("X-Forwarded-For", clientIp)
            .apply {
                if (bearerToken != null) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
                }
            }.body(objectMapper.writeValueAsString(payload))
            .exchange { _, res -> HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "") }

    private fun getWithBearer(
        path: String,
        bearerToken: String,
        clientIp: String = "10.10.1.99",
    ): Pair<HttpStatus, String> =
        apiClient()
            .get()
            .uri(path)
            .header("X-Forwarded-For", clientIp)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $bearerToken")
            .exchange { _, res -> HttpStatus.valueOf(res.statusCode.value()) to (res.bodyTo(String::class.java) ?: "") }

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
}
