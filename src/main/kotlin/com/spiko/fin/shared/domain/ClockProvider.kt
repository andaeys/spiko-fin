package com.spiko.fin.shared.domain

import java.time.Clock
import java.time.Instant

/**
 * Injectable time provider port for deterministic unit and integration testing.
 */
interface ClockProvider {
    fun clock(): Clock

    fun now(): Instant = clock().instant()
}

/**
 * Production UTC system clock provider (wired as a Spring bean in shared.config).
 */
class SystemClockProvider(
    private val systemClock: Clock = Clock.systemUTC(),
) : ClockProvider {
    override fun clock(): Clock = systemClock
}
