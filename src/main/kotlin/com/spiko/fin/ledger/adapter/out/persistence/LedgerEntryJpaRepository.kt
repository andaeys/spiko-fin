package com.spiko.fin.ledger.adapter.out.persistence

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface LedgerEntryJpaRepository : JpaRepository<LedgerEntryJpaEntity, UUID>
