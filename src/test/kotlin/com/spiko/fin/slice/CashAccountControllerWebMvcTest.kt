package com.spiko.fin.slice

import com.spiko.fin.account.adapter.`in`.web.CashAccountController
import com.spiko.fin.account.application.port.`in`.CashTransactionResult
import com.spiko.fin.account.application.port.`in`.DepositCommand
import com.spiko.fin.account.application.port.`in`.DepositUseCase
import com.spiko.fin.account.application.port.`in`.GetAccountBalanceUseCase
import com.spiko.fin.account.application.port.`in`.WithdrawCommand
import com.spiko.fin.account.application.port.`in`.WithdrawUseCase
import com.spiko.fin.account.domain.AccountStatus
import com.spiko.fin.account.domain.CashAccount
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.shared.domain.AccountFrozenException
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.IdempotencyKeyConflictException
import com.spiko.fin.shared.domain.InsufficientFundsException
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.ResourceNotFoundException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.idempotency.IdempotencyService
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [CashAccountController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    CashAccountControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("CashAccountController WebMvc Slice Tests")
class CashAccountControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var getAccountBalanceUseCase: GetAccountBalanceUseCase

    @Autowired
    private lateinit var depositUseCase: DepositUseCase

    @Autowired
    private lateinit var withdrawUseCase: WithdrawUseCase

    private val investorUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
    private val accountUuid = UUID.fromString("019a7c2b-8f1a-7c00-9b44-2f2e3a4b5c6d")
    private val fixedInstant = Instant.parse("2026-12-10T06:30:00Z")

    @BeforeEach
    fun resetMocks() {
        clearAllMocks()
    }

    @Test
    fun `GET me binds @CurrentUser strictly from JWT sub and returns plain-string balance`() {
        every { getAccountBalanceUseCase.getUserCashAccount(UserId(investorUuid), "USD") } returns
            CashAccount(
                id = AccountId(accountUuid),
                userId = UserId(investorUuid),
                accountType = LedgerAccountType.USER_CASH,
                balance = Money.of("1250.5000", "USD"),
                status = AccountStatus.ACTIVE,
                version = 3L,
                updatedAt = fixedInstant,
            )

        mockMvc
            .get("/api/v1/accounts/me") {
                with(roleJwt(investorUuid, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.accountId") { value(accountUuid.toString()) }
                jsonPath("$.data.userId") { value(investorUuid.toString()) }
                jsonPath("$.data.currency") { value("USD") }
                jsonPath("$.data.balance") { value("1250.5000") }
                jsonPath("$.data.status") { value("ACTIVE") }
            }
    }

    @Test
    fun `POST deposit binds @CurrentUser ignoring payload ids and returns 200 OK`() {
        val txId = LedgerTransactionId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-3f2e3a4b5c6d"))
        val commandSlot = slot<DepositCommand>()
        every { depositUseCase.deposit(capture(commandSlot)) } returns
            CashTransactionResult(
                transactionId = txId,
                accountId = AccountId(accountUuid),
                operationType = LedgerReferenceType.DEPOSIT,
                amount = Money.of("500.0000", "USD"),
                balanceAfter = Money.of("1750.5000", "USD"),
                createdAt = fixedInstant,
                replayed = false,
            )

        val bodyJson =
            """
            {
              "amount": 500.00,
              "currency": "USD",
              "description": "ACH top-up",
              "userId": "99999999-9999-7000-8000-999999999999",
              "accountId": "88888888-8888-7000-8000-888888888888"
            }
            """.trimIndent()

        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "dep-key-001")
                contentType = MediaType.APPLICATION_JSON
                content = bodyJson
            }.andExpect {
                status { isOk() }
                header { doesNotExist(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED) }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.transactionId") { value(txId.toString()) }
                jsonPath("$.data.operationType") { value("DEPOSIT") }
                jsonPath("$.data.amount") { value("500.0000") }
                jsonPath("$.data.balanceAfter") { value("1750.5000") }
                jsonPath("$.data.replayed") { value(false) }
            }

        assertThat(commandSlot.captured.userId).isEqualTo(UserId(investorUuid))
        assertThat(commandSlot.captured.amount).isEqualByComparingTo(BigDecimal("500.00"))
        assertThat(commandSlot.captured.idempotencyKey).isEqualTo("dep-key-001")
    }

    @Test
    fun `POST deposit returns Idempotency-Replayed header when replayed is true`() {
        val txId = LedgerTransactionId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-3f2e3a4b5c6d"))
        every { depositUseCase.deposit(any()) } returns
            CashTransactionResult(
                transactionId = txId,
                accountId = AccountId(accountUuid),
                operationType = LedgerReferenceType.DEPOSIT,
                amount = Money.of("500.0000", "USD"),
                balanceAfter = Money.of("1750.5000", "USD"),
                createdAt = fixedInstant,
                replayed = true,
            )

        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "dep-key-001")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":500.00,"currency":"USD"}"""
            }.andExpect {
                status { isOk() }
                header { string(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true") }
                jsonPath("$.data.replayed") { value(true) }
            }
    }

    @Test
    fun `POST withdraw returns 200 OK and sets Idempotency-Replayed header on replay`() {
        val txId = LedgerTransactionId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-4f2e3a4b5c6d"))
        val commandSlot = slot<WithdrawCommand>()
        every { withdrawUseCase.withdraw(capture(commandSlot)) } returns
            CashTransactionResult(
                transactionId = txId,
                accountId = AccountId(accountUuid),
                operationType = LedgerReferenceType.WITHDRAW,
                amount = Money.of("100.0000", "USD"),
                balanceAfter = Money.of("400.0000", "USD"),
                createdAt = fixedInstant,
                replayed = true,
            )

        mockMvc
            .post("/api/v1/accounts/withdraw") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "wd-key-001")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":100.00,"currency":"USD"}"""
            }.andExpect {
                status { isOk() }
                header { string(IdempotencyService.HEADER_IDEMPOTENCY_REPLAYED, "true") }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.operationType") { value("WITHDRAW") }
                jsonPath("$.data.amount") { value("100.0000") }
                jsonPath("$.data.balanceAfter") { value("400.0000") }
                jsonPath("$.data.replayed") { value(true) }
            }

        assertThat(commandSlot.captured.userId).isEqualTo(UserId(investorUuid))
    }

    @Test
    fun `mutating endpoints return 400 when Idempotency-Key is missing, blank, or exceeds 64 chars`() {
        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":50.00}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "   ")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":50.00}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("MISSING_REQUIRED_HEADER") }
            }

        mockMvc
            .post("/api/v1/accounts/withdraw") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "k".repeat(65))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":50.00}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `mutating endpoints reject invalid DTO bounds with 400 VALIDATION_FAILED`() {
        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "valid-key-1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":0,"currency":"US","description":"${"a".repeat(501)}"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                jsonPath("$.error.details.length()") { value(3) }
            }

        mockMvc
            .post("/api/v1/accounts/withdraw") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "valid-key-2")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":10.12345}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }

        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "valid-key-cap")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":10000000.0001}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `domain exceptions map to expected 422 and 404 ApiResponse errors`() {
        every { withdrawUseCase.withdraw(any()) } throws InsufficientFundsException()
        mockMvc
            .post("/api/v1/accounts/withdraw") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "wd-err-1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":100.00}"""
            }.andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.error.code") { value("INSUFFICIENT_FUNDS") }
            }

        every { depositUseCase.deposit(any()) } throws AccountFrozenException()
        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "dep-err-1")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":100.00}"""
            }.andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.error.code") { value("ACCOUNT_FROZEN") }
            }

        every { depositUseCase.deposit(any()) } throws IdempotencyKeyConflictException()
        mockMvc
            .post("/api/v1/accounts/deposit") {
                with(roleJwt(investorUuid, "INVESTOR"))
                header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "dep-err-2")
                contentType = MediaType.APPLICATION_JSON
                content = """{"amount":100.00}"""
            }.andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.error.code") { value("IDEMPOTENCY_KEY_CONFLICT") }
            }

        every { getAccountBalanceUseCase.getUserCashAccount(any(), any()) } throws ResourceNotFoundException()
        mockMvc
            .get("/api/v1/accounts/me") {
                with(roleJwt(investorUuid, "INVESTOR"))
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `ADMIN and AUDITOR roles receive 403 FORBIDDEN on all account endpoints`() {
        listOf("ADMIN", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/accounts/me") {
                    with(roleJwt(investorUuid, role))
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }

            mockMvc
                .post("/api/v1/accounts/deposit") {
                    with(roleJwt(investorUuid, role))
                    header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "rbac-dep-$role")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"amount":10.00}"""
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }

            mockMvc
                .post("/api/v1/accounts/withdraw") {
                    with(roleJwt(investorUuid, role))
                    header(IdempotencyService.HEADER_IDEMPOTENCY_KEY, "rbac-wd-$role")
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"amount":10.00}"""
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }
    }

    private fun roleJwt(
        userId: UUID,
        role: String,
    ) = jwt()
        .jwt { builder ->
            builder
                .subject(userId.toString())
                .jti("jti-$role")
                .claim("roles", listOf(role))
                .expiresAt(fixedInstant.plusSeconds(900))
        }.authorities(SimpleGrantedAuthority("ROLE_$role"))
}

@TestConfiguration
class CashAccountControllerSliceConfig {
    @Bean
    fun getAccountBalanceUseCase(): GetAccountBalanceUseCase = mockk()

    @Bean
    fun depositUseCase(): DepositUseCase = mockk()

    @Bean
    fun withdrawUseCase(): WithdrawUseCase = mockk()
}
