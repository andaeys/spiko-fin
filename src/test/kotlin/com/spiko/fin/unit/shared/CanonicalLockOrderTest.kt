package com.spiko.fin.unit.shared

import com.spiko.fin.shared.domain.AccountId
import com.spiko.fin.shared.domain.CanonicalLockOrder
import com.spiko.fin.shared.domain.HoldingLockKey
import com.spiko.fin.shared.domain.ProductId
import com.spiko.fin.shared.domain.UserId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

@DisplayName("CanonicalLockOrder Unit Tests")
class CanonicalLockOrderTest {
    @Test
    fun `compareUuidsUnsigned orders by unsigned MSB then unsigned LSB matching PostgreSQL`() {
        val lowMsb = UUID.fromString("7fffffff-0000-0000-0000-000000000001")
        val highBitMsb = UUID.fromString("80000000-0000-0000-0000-000000000001")
        val maxMsb = UUID.fromString("ffffffff-0000-0000-0000-000000000001")

        // Signed UUID.compareTo treats 0x8000... as negative (< 0x7fff...), unlike PostgreSQL UUID ordering.
        assertThat(highBitMsb.compareTo(lowMsb)).isLessThan(0)

        assertThat(CanonicalLockOrder.compareUuidsUnsigned(lowMsb, highBitMsb)).isLessThan(0)
        assertThat(CanonicalLockOrder.compareUuidsUnsigned(highBitMsb, lowMsb)).isGreaterThan(0)
        assertThat(CanonicalLockOrder.compareUuidsUnsigned(highBitMsb, maxMsb)).isLessThan(0)

        val sameMsbLowLsb = UUID.fromString("80000000-0000-0000-7fff-ffffffffffff")
        val sameMsbHighBitLsb = UUID.fromString("80000000-0000-0000-8000-000000000000")
        assertThat(CanonicalLockOrder.compareUuidsUnsigned(sameMsbLowLsb, sameMsbHighBitLsb)).isLessThan(0)
        assertThat(CanonicalLockOrder.compareUuidsUnsigned(sameMsbHighBitLsb, sameMsbLowLsb)).isGreaterThan(0)
        assertThat(CanonicalLockOrder.compareUuidsUnsigned(sameMsbLowLsb, sameMsbLowLsb)).isZero()
    }

    @Test
    fun `orderAccountIds deduplicates and sorts ascending by unsigned UUID`() {
        val accLow = AccountId(UUID.fromString("00000000-0000-7000-8000-000000000001"))
        val accMid = AccountId(UUID.fromString("7fffffff-0000-7000-8000-000000000002"))
        val accHigh = AccountId(UUID.fromString("80000000-0000-7000-8000-000000000003"))

        val ordered = CanonicalLockOrder.orderAccountIds(listOf(accHigh, accLow, accMid, accLow, accHigh))

        assertThat(ordered).containsExactly(accLow, accMid, accHigh)
    }

    @Test
    fun `HoldingLockKey compares userId unsigned then productId unsigned and orderHoldingKeys deduplicates`() {
        val userLow = UserId(UUID.fromString("7fffffff-0000-0000-0000-000000000001"))
        val userHigh = UserId(UUID.fromString("80000000-0000-0000-0000-000000000001"))
        val prodLow = ProductId(UUID.fromString("7fffffff-0000-0000-0000-000000000010"))
        val prodHigh = ProductId(UUID.fromString("80000000-0000-0000-0000-000000000010"))

        val k1 = HoldingLockKey(userLow, prodLow)
        val k2 = HoldingLockKey(userLow, prodHigh)
        val k3 = HoldingLockKey(userHigh, prodLow)

        assertThat(k1).isLessThan(k2)
        assertThat(k2).isLessThan(k3)
        assertThat(userLow.compareTo(userHigh)).isEqualTo(userLow.value.compareTo(userHigh.value))

        val ordered = CanonicalLockOrder.orderHoldingKeys(listOf(k3, k1, k2, k1, k3))
        assertThat(ordered).containsExactly(k1, k2, k3)
    }

    @Test
    fun `lockAccountsInOrder acquires locks once per distinct account in canonical order`() {
        val acc1 = AccountId(UUID.fromString("90000000-0000-0000-0000-000000000001"))
        val acc2 = AccountId(UUID.fromString("10000000-0000-0000-0000-000000000001"))
        val acc3 = AccountId(UUID.fromString("80000000-0000-0000-0000-000000000001"))
        val acquisitionOrder = mutableListOf<AccountId>()

        val locked =
            CanonicalLockOrder.lockAccountsInOrder(listOf(acc1, acc2, acc3, acc2)) { accountId ->
                acquisitionOrder += accountId
                "locked-${accountId.value}"
            }

        assertThat(acquisitionOrder).containsExactly(acc2, acc3, acc1)
        assertThat(locked.keys).containsExactly(acc2, acc3, acc1)
        assertThat(locked[acc2]).isEqualTo("locked-${acc2.value}")
    }

    @Test
    fun `lockAccountsThenHoldings acquires all accounts in Step 1 before holdings in Step 2`() {
        val accHigh = AccountId(UUID.fromString("f0000000-0000-0000-0000-000000000001"))
        val accLow = AccountId(UUID.fromString("01000000-0000-0000-0000-000000000001"))
        val keyHigh =
            HoldingLockKey(
                userId = UserId(UUID.fromString("80000000-0000-0000-0000-000000000001")),
                productId = ProductId(UUID.fromString("01000000-0000-0000-0000-000000000001")),
            )
        val keyLow =
            HoldingLockKey(
                userId = UserId(UUID.fromString("10000000-0000-0000-0000-000000000001")),
                productId = ProductId(UUID.fromString("02000000-0000-0000-0000-000000000001")),
            )

        val trace = mutableListOf<String>()
        val resources =
            CanonicalLockOrder.lockAccountsThenHoldings(
                accountIds = listOf(accHigh, accLow, accHigh),
                holdingKeys = listOf(keyHigh, keyLow, keyHigh),
                acquireAccountLock = { accountId ->
                    trace += "account:${accountId.value}"
                    accountId.value.toString()
                },
                acquireHoldingLock = { holdingKey ->
                    trace += "holding:${holdingKey.userId.value}:${holdingKey.productId.value}"
                    "${holdingKey.userId.value}:${holdingKey.productId.value}"
                },
            )

        assertThat(trace).containsExactly(
            "account:${accLow.value}",
            "account:${accHigh.value}",
            "holding:${keyLow.userId.value}:${keyLow.productId.value}",
            "holding:${keyHigh.userId.value}:${keyHigh.productId.value}",
        )
        assertThat(resources.accounts.keys).containsExactly(accLow, accHigh)
        assertThat(resources.holdings.keys).containsExactly(keyLow, keyHigh)
    }
}
