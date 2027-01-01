package com.spiko.fin.auth.adapter.out.persistence

import com.spiko.fin.auth.application.port.out.UserRepositoryPort
import com.spiko.fin.auth.domain.User
import com.spiko.fin.shared.domain.ResourceAlreadyExistsException
import com.spiko.fin.shared.domain.UserId
import com.spiko.fin.shared.persistence.SqlStateExtractor
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component

@Component
class UserPersistenceAdapter(
    private val userJpaRepository: UserJpaRepository,
) : UserRepositoryPort {
    override fun existsByEmail(email: String): Boolean = userJpaRepository.existsByEmail(email)

    override fun findByEmail(email: String): User? = userJpaRepository.findByEmail(email)?.toDomain()

    override fun findById(id: UserId): User? =
        userJpaRepository
            .findById(id.value)
            .orElse(null)
            ?.toDomain()

    override fun save(user: User): User =
        try {
            userJpaRepository.saveAndFlush(UserJpaEntity.fromDomain(user)).toDomain()
        } catch (ex: DataIntegrityViolationException) {
            if (SqlStateExtractor.findSqlState(ex) == SqlStateExtractor.SQLSTATE_UNIQUE_VIOLATION) {
                throw ResourceAlreadyExistsException(
                    message = "An account with this email already exists.",
                    cause = ex,
                )
            }
            throw ex
        }
}
