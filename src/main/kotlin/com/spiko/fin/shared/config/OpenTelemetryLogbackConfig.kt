package com.spiko.fin.shared.config

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile

/**
 * Installs Spring Boot's auto-configured OpenTelemetry SDK into the Logback OTLP appender
 * so application logs ship with traceId/spanId correlation directly to Grafana Loki.
 * Uses ObjectProvider rather than @ConditionalOnBean to avoid user-config vs auto-config ordering traps.
 */
@Configuration
@Profile("!test")
class OpenTelemetryLogbackConfig(
    private val openTelemetryProvider: ObjectProvider<OpenTelemetry>,
) : InitializingBean {
    override fun afterPropertiesSet() {
        openTelemetryProvider.ifAvailable { openTelemetry ->
            OpenTelemetryAppender.install(openTelemetry)
        }
    }
}
