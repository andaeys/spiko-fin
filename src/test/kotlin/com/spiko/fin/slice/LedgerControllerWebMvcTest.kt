package com.spiko.fin.slice

import com.spiko.fin.ledger.adapter.`in`.web.LedgerController
import com.spiko.fin.ledger.application.port.`in`.LedgerEntryPage
import com.spiko.fin.ledger.application.port.`in`.QueryLedgerUseCase
import com.spiko.fin.ledger.application.port.`in`.QueryUserLedgerCommand
import com.spiko.fin.ledger.application.port.`in`.ReconcileLedgerUseCase
import com.spiko.fin.ledger.domain.AccountBalanceDiscrepancy
import com.spiko.fin.ledger.domain.LedgerAccountType
import com.spiko.fin.ledger.domain.LedgerEntryDetail
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.ReconciliationReport
import com.spiko.fin.ledger.domain.TransactionImbalance
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ErrorDetail
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.ValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant
import java.util.UUID

@WebMvcTest(controllers = [LedgerController::class])
@Import(
    SpikoWebMvcSliceSupportConfig::class,
    LedgerControllerSliceConfig::class,
)
@ActiveProfiles("test")
@DisplayName("LedgerController WebMvc Slice Tests")
class LedgerControllerWebMvcTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var queryLedgerUseCase: QueryLedgerUseCase

    @Autowired
    private lateinit var reconcileLedgerUseCase: ReconcileLedgerUseCase

    @Test
    fun `ledger me binds @CurrentUser from JWT and returns paginated plain-string BigDecimal entries`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val entry = sampleLedgerEntry()
        val commandSlot = slot<QueryUserLedgerCommand>()

        every { queryLedgerUseCase.getUserLedger(capture(commandSlot)) } returns
            LedgerEntryPage(
                items = listOf(entry),
                page = 1,
                size = 10,
                totalElements = 11L,
                totalPages = 2,
                hasNext = false,
                hasPrevious = true,
            )

        mockMvc
            .get("/api/v1/ledger/me?currency=USD&page=1&size=10") {
                with(roleJwt(userId, "INVESTOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.items[0].entryId") { value(entry.entryId.toString()) }
                jsonPath("$.data.items[0].transactionId") { value(entry.transactionId.toString()) }
                jsonPath("$.data.items[0].accountId") { value(entry.accountId.toString()) }
                jsonPath("$.data.items[0].referenceType") { value("DEPOSIT") }
                jsonPath("$.data.items[0].entryType") { value("CREDIT") }
                jsonPath("$.data.items[0].amount") { value("250.0000") }
                jsonPath("$.data.items[0].balanceAfter") { value("250.0000") }
                jsonPath("$.data.items[0].currency") { value("USD") }
                jsonPath("$.data.pagination.page") { value(1) }
                jsonPath("$.data.pagination.totalElements") { value(11) }
                jsonPath("$.data.pagination.hasPrevious") { value(true) }
                jsonPath("$.meta.pagination.totalElements") { value(11) }
            }

        assertThat(commandSlot.captured.userId).isEqualTo(UserId(userId))
        assertThat(commandSlot.captured.currency).isEqualTo("USD")
        assertThat(commandSlot.captured.page).isEqualTo(1)
        assertThat(commandSlot.captured.size).isEqualTo(10)
    }

    @Test
    fun `ledger me returns 400 VALIDATION_FAILED for invalid page, size, or currency`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")

        every {
            queryLedgerUseCase.getUserLedger(match { it.page < 0 })
        } throws ValidationException("Page index must be non-negative.", listOf(ErrorDetail("page", "Invalid")))
        every {
            queryLedgerUseCase.getUserLedger(match { it.size !in 1..100 })
        } throws ValidationException("Page size invalid.", listOf(ErrorDetail("size", "Invalid")))
        every {
            queryLedgerUseCase.getUserLedger(match { it.currency == "BAD" })
        } throws ValidationException("Invalid currency.", listOf(ErrorDetail("currency", "Invalid")))

        listOf(
            "/api/v1/ledger/me?page=-1",
            "/api/v1/ledger/me?size=101",
            "/api/v1/ledger/me?currency=BAD",
        ).forEach { url ->
            mockMvc
                .get(url) {
                    with(roleJwt(userId, "INVESTOR"))
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.success") { value(false) }
                    jsonPath("$.error.code") { value("VALIDATION_FAILED") }
                }
        }
    }

    @Test
    fun `ledger me rejects unauthenticated with 401 and non-investor roles with 403`() {
        val userId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")

        mockMvc
            .get("/api/v1/ledger/me")
            .andExpect {
                status { isUnauthorized() }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }

        listOf("ADMIN", "AUDITOR").forEach { role ->
            mockMvc
                .get("/api/v1/ledger/me") {
                    with(roleJwt(userId, role))
                }.andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("FORBIDDEN") }
                }
        }
    }

    @Test
    fun `admin ledger reconcile returns 200 clean report for ADMIN`() {
        val adminId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val checkedAt = Instant.parse("2026-12-10T06:45:00Z")

        every { reconcileLedgerUseCase.reconcile() } returns
            ReconciliationReport(
                checkedAt = checkedAt,
                transactionsChecked = 10L,
                accountsChecked = 4L,
                transactionImbalances = emptyList(),
                accountDiscrepancies = emptyList(),
            )

        mockMvc
            .get("/api/v1/admin/ledger/reconcile") {
                with(roleJwt(adminId, "ADMIN"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.balanced") { value(true) }
                jsonPath("$.data.transactionsChecked") { value(10) }
                jsonPath("$.data.accountsChecked") { value(4) }
                jsonPath("$.data.unbalancedTransactionsCount") { value(0) }
                jsonPath("$.data.accountDiscrepanciesCount") { value(0) }
            }
    }

    @Test
    fun `admin ledger reconcile returns 200 drift report with plain-string BigDecimal for AUDITOR`() {
        val auditorId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")
        val checkedAt = Instant.parse("2026-12-10T06:45:00Z")
        val imbalanceTxId = LedgerTransactionId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-6f2e3a4b5c6d"))
        val discrepancyAccountId = AccountId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-7f2e3a4b5c6d"))

        every { reconcileLedgerUseCase.reconcile() } returns
            ReconciliationReport(
                checkedAt = checkedAt,
                transactionsChecked = 10L,
                accountsChecked = 4L,
                transactionImbalances =
                    listOf(
                        TransactionImbalance(
                            transactionId = imbalanceTxId,
                            currency = "USD",
                            totalDebits = Money.of("100.00"),
                            totalCredits = Money.of("95.00"),
                            discrepancy = Money.of("5.00"),
                        ),
                    ),
                accountDiscrepancies =
                    listOf(
                        AccountBalanceDiscrepancy(
                            accountId = discrepancyAccountId,
                            accountType = LedgerAccountType.USER_CASH,
                            currency = "USD",
                            recordedBalance = Money.of("200.00"),
                            ledgerBalance = Money.of("195.00"),
                            discrepancy = Money.of("5.00"),
                        ),
                    ),
            )

        mockMvc
            .get("/api/v1/admin/ledger/reconcile") {
                with(roleJwt(auditorId, "AUDITOR"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data.balanced") { value(false) }
                jsonPath("$.data.unbalancedTransactionsCount") { value(1) }
                jsonPath("$.data.accountDiscrepanciesCount") { value(1) }
                jsonPath("$.data.transactionImbalances[0].totalDebits") { value("100.0000") }
                jsonPath("$.data.transactionImbalances[0].discrepancy") { value("5.0000") }
                jsonPath("$.data.accountDiscrepancies[0].recordedBalance") { value("200.0000") }
                jsonPath("$.data.accountDiscrepancies[0].discrepancy") { value("5.0000") }
            }
    }

    @Test
    fun `admin ledger reconcile returns 403 for INVESTOR and 401 when unauthenticated`() {
        val investorId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d")

        mockMvc
            .get("/api/v1/admin/ledger/reconcile") {
                with(roleJwt(investorId, "INVESTOR"))
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("FORBIDDEN") }
            }

        mockMvc
            .get("/api/v1/admin/ledger/reconcile")
            .andExpect {
                status { isUnauthorized() }
                jsonPath("$.success") { value(false) }
                jsonPath("$.error.code") { value("UNAUTHORIZED") }
            }
    }

    private fun sampleLedgerEntry(): LedgerEntryDetail =
        LedgerEntryDetail(
            entryId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-2f2e3a4b5c6d"),
            transactionId = LedgerTransactionId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-3f2e3a4b5c6d")),
            accountId = AccountId(UUID.fromString("019a7c2b-8f1a-7c00-9b44-4f2e3a4b5c6d")),
            referenceType = LedgerReferenceType.DEPOSIT,
            referenceId = UUID.fromString("019a7c2b-8f1a-7c00-9b44-5f2e3a4b5c6d"),
            description = "Cash deposit",
            entryType = LedgerEntryType.CREDIT,
            amount = Money.of("250.00", "USD"),
            balanceAfter = Money.of("250.00", "USD"),
            createdAt = Instant.parse("2026-12-10T06:00:00Z"),
        )

    private fun roleJwt(
        userId: UUID,
        role: String,
    ) = jwt()
        .jwt { builder ->
            builder
                .subject(userId.toString())
                .jti("jti-${role.lowercase()}-001")
                .claim("roles", listOf(role))
                .expiresAt(Instant.parse("2026-12-10T12:00:00Z"))
        }.authorities(SimpleGrantedAuthority("ROLE_$role"))
}

@TestConfiguration
class LedgerControllerSliceConfig {
    @Bean
    fun queryLedgerUseCase(): QueryLedgerUseCase = mockk()

    @Bean
    fun reconcileLedgerUseCase(): ReconcileLedgerUseCase = mockk()
}
