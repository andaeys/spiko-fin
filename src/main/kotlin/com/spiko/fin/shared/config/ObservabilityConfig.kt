package com.spiko.fin.shared.config

import com.spiko.fin.shared.domain.ClockProvider
import com.spiko.fin.shared.domain.SystemClockProvider
import io.micrometer.observation.ObservationRegistry
import io.micrometer.observation.aop.ObservedAspect
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Shared observability and infrastructure beans:
 * - Deterministic UTC [ClockProvider]
 * - [@Observed] AOP aspect for business use-case tracing spans
 */
@Configuration
@EnableConfigurationProperties(RateLimitProperties::class)
class ObservabilityConfig {
    @Bean
    @ConditionalOnMissingBean
    fun clockProvider(): ClockProvider = SystemClockProvider()

    @Bean
    @ConditionalOnBean(ObservationRegistry::class)
    @ConditionalOnMissingBean
    fun observedAspect(observationRegistry: ObservationRegistry): ObservedAspect = ObservedAspect(observationRegistry)
}
