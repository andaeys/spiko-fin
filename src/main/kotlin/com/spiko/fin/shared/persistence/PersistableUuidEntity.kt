package com.spiko.fin.shared.persistence

import jakarta.persistence.Column
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PostLoad
import jakarta.persistence.PostPersist
import jakarta.persistence.Transient
import org.springframework.data.domain.Persistable
import java.util.UUID

/**
 * Shared JPA superclass for entities with pre-assigned UUIDv7 primary keys.
 * Prevents Hibernate from executing a redundant SELECT before INSERT for newly created aggregates.
 */
@MappedSuperclass
abstract class PersistableUuidEntity(
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private val id: UUID,
    @Transient
    private var isNewRecord: Boolean = true,
) : Persistable<UUID> {
    override fun getId(): UUID = id

    override fun isNew(): Boolean = isNewRecord

    @PostPersist
    @PostLoad
    internal fun markPersisted() {
        isNewRecord = false
    }
}
