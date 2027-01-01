package com.spiko.fin.unit.product

import com.spiko.fin.product.adapter.out.persistence.InvestmentProductJpaRepository
import com.spiko.fin.product.adapter.out.persistence.ProductPersistenceAdapter
import com.spiko.fin.product.adapter.out.persistence.ProductPriceHistoryJpaRepository
import com.spiko.fin.product.domain.InvestmentProduct
import com.spiko.fin.product.domain.ProductType
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Instant

@DisplayName("ProductPersistenceAdapter Unit Tests")
class ProductPersistenceAdapterTest {
    private val productRepo = mockk<InvestmentProductJpaRepository>()
    private val priceRepo = mockk<ProductPriceHistoryJpaRepository>(relaxed = true)
    private val adapter = ProductPersistenceAdapter(productRepo, priceRepo)
    private val created =
        InvestmentProduct.create(
            code = "TBILL_01",
            name = "Treasury Bill",
            productType = ProductType.MONEY_MARKET,
            currency = "USD",
            currentNav = BigDecimal("100.00"),
            minInvestmentAmount = BigDecimal("10.00"),
            feeBps = 10,
            now = Instant.parse("2027-01-01T00:00:00Z"),
        )

    @Test
    fun `create translates SQLState 23505 DataIntegrityViolationException to ResourceAlreadyExistsException`() {
        val dupException = DataIntegrityViolationException("duplicate key", SQLException("unique", "23505"))
        every { productRepo.saveAndFlush(any()) } throws dupException

        assertThatThrownBy { adapter.create(created.product, created.initialPricePoint) }
            .isInstanceOf(ResourceAlreadyExistsException::class.java)
            .hasCause(dupException)
    }

    @Test
    fun `create rethrows non-23505 DataIntegrityViolationException instead of masking it`() {
        val fkException = DataIntegrityViolationException("fk violation", SQLException("fk", "23503"))
        every { productRepo.saveAndFlush(any()) } throws fkException

        assertThatThrownBy { adapter.create(created.product, created.initialPricePoint) }
            .isSameAs(fkException)

        val noSqlStateException = DataIntegrityViolationException("check constraint failed", RuntimeException("boom"))
        every { productRepo.saveAndFlush(any()) } throws noSqlStateException

        assertThatThrownBy { adapter.create(created.product, created.initialPricePoint) }
            .isSameAs(noSqlStateException)
    }

    @Test
    fun `create handles cyclic Throwable cause chain safely without infinite loop`() {
        val root =
            object : RuntimeException("cyclic root") {
                override val cause: Throwable
                    get() = this
            }
        val cyclicWrapper = DataIntegrityViolationException("cyclic wrapper", root)
        every { productRepo.saveAndFlush(any()) } throws cyclicWrapper

        assertThatThrownBy { adapter.create(created.product, created.initialPricePoint) }
            .isSameAs(cyclicWrapper)
    }
}
