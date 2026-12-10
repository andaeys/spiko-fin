package com.spiko.fin.unit.ledger

import com.spiko.fin.ledger.application.port.`in`.LedgerEntryPage
import com.spiko.fin.ledger.application.port.`in`.QueryUserLedgerCommand
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.application.service.LedgerQueryService
import com.spiko.fin.ledger.domain.LedgerEntryDetail
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.LedgerTransactionId
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

@DisplayName("LedgerQueryService Unit Tests")
class LedgerQueryServiceTest {
    private val ledgerRepositoryPort = mockk<LedgerRepositoryPort>()
    private val service = LedgerQueryService(ledgerRepositoryPort)
    private val userId = UserId.generate()

    @Test
    fun `getUserLedger normalizes currency and delegates valid pagination parameters`() {
        val entry =
            LedgerEntryDetail(
                entryId = UuidV7.next(),
                transactionId = LedgerTransactionId.generate(),
                accountId = AccountId.generate(),
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Initial deposit",
                entryType = LedgerEntryType.CREDIT,
                amount = Money.of("250.00", "USD"),
                balanceAfter = Money.of("250.00", "USD"),
                createdAt = Instant.parse("2026-12-10T06:00:00Z"),
            )
        val expectedPage =
            LedgerEntryPage(
                items = listOf(entry),
                page = 0,
                size = 20,
                totalElements = 1L,
                totalPages = 1,
                hasNext = false,
                hasPrevious = false,
            )
        every {
            ledgerRepositoryPort.findUserLedgerEntries(
                userId = userId,
                currency = "USD",
                page = 0,
                size = 20,
            )
        } returns expectedPage

        val result =
            service.getUserLedger(
                QueryUserLedgerCommand(
                    userId = userId,
                    currency = " usd ",
                    page = 0,
                    size = 20,
                ),
            )

        assertThat(result).isEqualTo(expectedPage)
        verify(exactly = 1) {
            ledgerRepositoryPort.findUserLedgerEntries(userId, "USD", 0, 20)
        }
    }

    @Test
    fun `getUserLedger rejects negative page index with ValidationException`() {
        assertThatThrownBy {
            service.getUserLedger(QueryUserLedgerCommand(userId = userId, page = -1, size = 20))
        }.isInstanceOf(ValidationException::class.java)
        verify(exactly = 0) { ledgerRepositoryPort.findUserLedgerEntries(any(), any(), any(), any()) }
    }

    @Test
    fun `getUserLedger rejects size outside 1 to MAX_SIZE with ValidationException`() {
        listOf(0, -5, QueryUserLedgerCommand.MAX_SIZE + 1).forEach { invalidSize ->
            assertThatThrownBy {
                service.getUserLedger(QueryUserLedgerCommand(userId = userId, page = 0, size = invalidSize))
            }.isInstanceOf(ValidationException::class.java)
        }
        verify(exactly = 0) { ledgerRepositoryPort.findUserLedgerEntries(any(), any(), any(), any()) }
    }

    @Test
    fun `getUserLedger rejects invalid currency code with ValidationException`() {
        listOf("", "US", "EURO", "12A").forEach { badCurrency ->
            assertThatThrownBy {
                service.getUserLedger(QueryUserLedgerCommand(userId = userId, currency = badCurrency))
            }.isInstanceOf(ValidationException::class.java)
        }
        verify(exactly = 0) { ledgerRepositoryPort.findUserLedgerEntries(any(), any(), any(), any()) }
    }
}
