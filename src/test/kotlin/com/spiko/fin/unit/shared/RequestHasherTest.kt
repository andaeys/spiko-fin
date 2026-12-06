package com.spiko.fin.unit.shared

import com.spiko.fin.shared.idempotency.RequestHasher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal

@DisplayName("RequestHasher Unit Tests")
class RequestHasherTest {
    private val objectMapper = JsonMapper.builder().build()
    private val hasher = RequestHasher(objectMapper)

    @Test
    fun `hash produces identical 64-char SHA-256 hex digest regardless of key ordering`() {
        val jsonA = """{"amount":"500.0000","currency":"USD","meta":{"b":2,"a":1},"tags":["x","y"]}"""
        val jsonB =
            """{ "tags" : [ "x" , "y" ], "meta" : { "a" : 1, "b" : 2 }, """ +
                """"currency" : "USD", "amount" : "500.0000" }"""

        val hashA = hasher.hashRawJson(jsonA)
        val hashB = hasher.hashRawJson(jsonB)

        assertThat(hashA).hasSize(64)
        assertThat(hashA).isEqualTo(hashB)
    }

    @Test
    fun `hash detects payload value changes and handles null or data class objects`() {
        val payload1 = mapOf("amount" to BigDecimal("100.00"), "productCode" to "SPIKO-MMF")
        val payload2 = mapOf("productCode" to "SPIKO-MMF", "amount" to BigDecimal("100.00"))
        val payloadDifferent = mapOf("productCode" to "SPIKO-GOLD", "amount" to BigDecimal("100.00"))

        val h1 = hasher.hash(payload1)
        val h2 = hasher.hash(payload2)
        val hDiff = hasher.hash(payloadDifferent)
        val hNull = hasher.hash(null)

        assertThat(h1).isEqualTo(h2)
        assertThat(h1).isNotEqualTo(hDiff)
        assertThat(hNull).hasSize(64)
    }
}
