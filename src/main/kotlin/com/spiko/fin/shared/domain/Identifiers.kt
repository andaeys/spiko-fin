package com.spiko.fin.shared.domain

import com.fasterxml.uuid.Generators
import java.util.UUID

/**
 * Strongly-typed domain identifiers using Kotlin value classes (zero runtime allocation overhead).
 */
@JvmInline
value class UserId(
    val value: UUID,
) : Comparable<UserId> {
    override fun compareTo(other: UserId): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    companion object {
        fun generate(): UserId = UserId(UuidV7.next())
    }
}

@JvmInline
value class AccountId(
    val value: UUID,
) : Comparable<AccountId> {
    override fun compareTo(other: AccountId): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    companion object {
        fun generate(): AccountId = AccountId(UuidV7.next())
    }
}

@JvmInline
value class ProductId(
    val value: UUID,
) : Comparable<ProductId> {
    override fun compareTo(other: ProductId): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()

    companion object {
        fun generate(): ProductId = ProductId(UuidV7.next())
    }
}

@JvmInline
value class OrderId(
    val value: UUID,
) {
    override fun toString(): String = value.toString()

    companion object {
        fun generate(): OrderId = OrderId(UuidV7.next())
    }
}

@JvmInline
value class LedgerTransactionId(
    val value: UUID,
) {
    override fun toString(): String = value.toString()

    companion object {
        fun generate(): LedgerTransactionId = LedgerTransactionId(UuidV7.next())
    }
}

@JvmInline
value class HoldingId(
    val value: UUID,
) {
    override fun toString(): String = value.toString()

    companion object {
        fun generate(): HoldingId = HoldingId(UuidV7.next())
    }
}

/**
 * Time-ordered UUIDv7 generator preventing PostgreSQL B-Tree index fragmentation.
 */
object UuidV7 {
    private val generator = Generators.timeBasedEpochRandomGenerator()

    fun next(): UUID = generator.generate()
}
