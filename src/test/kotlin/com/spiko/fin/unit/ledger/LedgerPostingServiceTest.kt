package com.spiko.fin.unit.ledger

import com.spiko.fin.ledger.application.port.`in`.PostLedgerTransactionCommand
import com.spiko.fin.ledger.application.port.out.LedgerRepositoryPort
import com.spiko.fin.ledger.application.service.LedgerPostingService
import com.spiko.fin.ledger.domain.LedgerEntryDraft
import com.spiko.fin.ledger.domain.LedgerEntryType
import com.spiko.fin.ledger.domain.LedgerReferenceType
import com.spiko.fin.ledger.domain.LedgerTransaction
import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.LedgerImbalanceException
import com.spiko.fin.shared.domain.Money
import com.spiko.fin.shared.domain.UuidV7
import com.spiko.fin.shared.domain.ValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@DisplayName("LedgerPostingService Unit Tests")
class LedgerPostingServiceTest {
    private val fixedInstant = Instant.parse("2026-12-10T06:30:00Z")
    private val clockProvider =
        object : ClockProvider {
            override fun clock(): Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        }
    private val ledgerRepositoryPort = mockk<LedgerRepositoryPort>()
    private val service = LedgerPostingService(ledgerRepositoryPort, clockProvider)

    private val clearingAccount = AccountId.generate()
    private val userAccount = AccountId.generate()

    @Test
    fun `post creates balanced LedgerTransaction with clock timestamp and persists via port`() {
        val referenceId = UuidV7.next()
        val savedTxSlot = slot<LedgerTransaction>()
        every { ledgerRepositoryPort.save(capture(savedTxSlot)) } answers { firstArg() }

        val command =
            PostLedgerTransactionCommand(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = referenceId,
                description = "Investor USD deposit",
                entries =
                    listOf(
                        LedgerEntryDraft(
                            accountId = clearingAccount,
                            entryType = LedgerEntryType.DEBIT,
                            amount = Money.of("250.00"),
                            balanceAfter = Money.of("-250.00"),
                        ),
                        LedgerEntryDraft(
                            accountId = userAccount,
                            entryType = LedgerEntryType.CREDIT,
                            amount = Money.of("250.00"),
                            balanceAfter = Money.of("250.00"),
                        ),
                    ),
            )

        val result = service.post(command)

        assertThat(result).isEqualTo(savedTxSlot.captured)
        assertThat(result.referenceType).isEqualTo(LedgerReferenceType.DEPOSIT)
        assertThat(result.referenceId).isEqualTo(referenceId)
        assertThat(result.description).isEqualTo("Investor USD deposit")
        assertThat(result.createdAt).isEqualTo(fixedInstant)
        assertThat(result.entries).hasSize(2)
        verify(exactly = 1) { ledgerRepositoryPort.save(any()) }
    }

    @Test
    fun `post rejects unbalanced transaction before calling persistence port`() {
        val command =
            PostLedgerTransactionCommand(
                referenceType = LedgerReferenceType.DEPOSIT,
                referenceId = UuidV7.next(),
                description = "Unbalanced deposit",
                entries =
                    listOf(
                        LedgerEntryDraft(
                            accountId = clearingAccount,
                            entryType = LedgerEntryType.DEBIT,
                            amount = Money.of("100.00"),
                            balanceAfter = Money.of("-100.00"),
                        ),
                        LedgerEntryDraft(
                            accountId = userAccount,
                            entryType = LedgerEntryType.CREDIT,
                            amount = Money.of("99.00"),
                            balanceAfter = Money.of("99.00"),
                        ),
                    ),
            )

        assertThatThrownBy { service.post(command) }
            .isInstanceOf(LedgerImbalanceException::class.java)
        verify(exactly = 0) { ledgerRepositoryPort.save(any()) }
    }

    @Test
    fun `post rejects blank description before calling persistence port`() {
        val command =
            PostLedgerTransactionCommand(
                referenceType = LedgerReferenceType.WITHDRAW,
                referenceId = UuidV7.next(),
                description = "   ",
                entries =
                    listOf(
                        LedgerEntryDraft(
                            accountId = userAccount,
                            entryType = LedgerEntryType.DEBIT,
                            amount = Money.of("10.00"),
                            balanceAfter = Money.of("0.00"),
                        ),
                        LedgerEntryDraft(
                            accountId = clearingAccount,
                            entryType = LedgerEntryType.CREDIT,
                            amount = Money.of("10.00"),
                            balanceAfter = Money.of("-10.00"),
                        ),
                    ),
            )

        assertThatThrownBy { service.post(command) }
            .isInstanceOf(ValidationException::class.java)
        verify(exactly = 0) { ledgerRepositoryPort.save(any()) }
    }
}
