package com.spiko.fin.shared.config

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.module.SimpleModule
import java.math.BigDecimal

/**
 * Jackson 3 JSON customization for fintech precision safety:
 * - Serializes all [BigDecimal] values as exact plain decimal strings (never scientific notation or IEEE-754 floats).
 */
@Configuration
class JacksonConfig {
    @Bean
    fun fintechJsonMapperCustomizer(): JsonMapperBuilderCustomizer =
        JsonMapperBuilderCustomizer { builder ->
            val financialModule =
                SimpleModule("spiko-financial-module").apply {
                    addSerializer(BigDecimal::class.java, PlainStringBigDecimalSerializer())
                }
            builder.addModule(financialModule)
        }
}

private class PlainStringBigDecimalSerializer : ValueSerializer<BigDecimal>() {
    override fun serialize(
        value: BigDecimal,
        gen: JsonGenerator,
        ctxt: SerializationContext,
    ) {
        gen.writeString(value.toPlainString())
    }
}
