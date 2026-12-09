package com.spiko.fin.shared.idempotency

import com.spiko.fin.shared.domain.Sha256
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/**
 * Produces deterministic canonical SHA-256 hashes of request payloads for idempotency verification.
 * Equivalent JSON payloads with different key orderings or whitespace yield identical SHA-256 hex digests.
 */
@Component
class RequestHasher(
    private val objectMapper: ObjectMapper,
) {
    fun hash(payload: Any?): String {
        val canonicalJson = canonicalizeToJson(payload)
        return Sha256.hex(canonicalJson)
    }

    fun hashRawJson(rawJson: String): String {
        val tree = objectMapper.readTree(rawJson)
        val canonicalNode = sortNodeRecursively(tree)
        val canonicalJson = objectMapper.writeValueAsString(canonicalNode)
        return Sha256.hex(canonicalJson)
    }

    private fun canonicalizeToJson(payload: Any?): String {
        if (payload == null) {
            return "null"
        }
        val tree = objectMapper.valueToTree<JsonNode>(payload)
        val canonicalNode = sortNodeRecursively(tree)
        return objectMapper.writeValueAsString(canonicalNode)
    }

    private fun sortNodeRecursively(node: JsonNode): JsonNode =
        when {
            node.isObject -> {
                val sortedObject: ObjectNode = objectMapper.createObjectNode()
                val sortedKeys = node.propertyNames().sorted()
                for (key in sortedKeys) {
                    sortedObject.set(key, sortNodeRecursively(node.get(key)))
                }
                sortedObject
            }
            node.isArray -> {
                val arrayNode: ArrayNode = objectMapper.createArrayNode()
                for (element in node) {
                    arrayNode.add(sortNodeRecursively(element))
                }
                arrayNode
            }
            else -> node
        }
}
