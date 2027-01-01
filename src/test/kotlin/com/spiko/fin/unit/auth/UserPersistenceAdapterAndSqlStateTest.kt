package com.spiko.fin.unit.auth

import com.spiko.fin.auth.adapter.out.persistence.UserJpaRepository
import com.spiko.fin.auth.adapter.out.persistence.UserPersistenceAdapter
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.persistence.SqlStateExtractor
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import java.sql.SQLException

@DisplayName("UserPersistenceAdapter & SqlStateExtractor Unit Tests")
class UserPersistenceAdapterAndSqlStateTest {
    private val userJpaRepository = mockk<UserJpaRepository>()
    private val adapter = UserPersistenceAdapter(userJpaRepository)

    @Test
    fun `UserPersistenceAdapter translates only SQLState 23505 to ResourceAlreadyExistsException`() {
        val user = AuthTestFixtures.sampleUser()
        val uniqueEx = DataIntegrityViolationException("dup", SQLException("uk_users_email", "23505"))
        every { userJpaRepository.saveAndFlush(any()) } throws uniqueEx

        assertThatThrownBy { adapter.save(user) }
            .isInstanceOf(ResourceAlreadyExistsException::class.java)
            .hasCause(uniqueEx)

        listOf("22003", "23514", "23502", "23503").forEach { sqlState ->
            val nonUnique = DataIntegrityViolationException("db error", SQLException("constraint", sqlState))
            every { userJpaRepository.saveAndFlush(any()) } throws nonUnique

            assertThatThrownBy { adapter.save(user) }
                .isSameAs(nonUnique)
        }

        val bare = DataIntegrityViolationException("missing sqlState")
        every { userJpaRepository.saveAndFlush(any()) } throws bare
        assertThatThrownBy { adapter.save(user) }
            .isSameAs(bare)
    }

    @Test
    fun `SqlStateExtractor finds nested SQLState safely across cycles and enforces max depth`() {
        val rootSql = SQLException("overflow", "22003")
        val wrapped = RuntimeException("outer", IllegalStateException("mid", rootSql))
        assertThat(SqlStateExtractor.findSqlState(wrapped)).isEqualTo("22003")

        val cycleA = RuntimeException("a")
        val cycleB = RuntimeException("b", cycleA)
        cycleA.initCause(cycleB)
        assertThat(SqlStateExtractor.findSqlState(cycleA)).isNull()

        var deep: Throwable = SQLException("too deep", "23505")
        repeat(20) { deep = RuntimeException("layer-$it", deep) }
        assertThat(SqlStateExtractor.findSqlState(deep)).isNull()
    }
}
