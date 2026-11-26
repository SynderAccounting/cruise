package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Reads the [DeliverySettingKeys.JIRA_CREATE_DEFAULTS] setting — an object keyed by Jira customfield
 * id whose values are field descriptors `{label,type,required,options,default}` (or, for backward
 * compatibility, a bare default value) — and serializes field values into Jira's create-payload
 * wire shapes. Used by the chat "create task" popup and by silent bot creations (Slack).
 */
@Component
class JiraCreateFields(
    private val settings: DeliverySettingsResolver,
    private val mapper: ObjectMapper,
) {
    fun descriptors(): List<JiraFieldDescriptor> {
        val raw = settings.getString(DeliverySettingKeys.JIRA_CREATE_DEFAULTS, "").trim()
        if (raw.isEmpty() || raw == "{}") return emptyList()
        val root =
            try {
                mapper.readTree(raw)
            } catch (e: Exception) {
                logger.warn { "Invalid ${DeliverySettingKeys.JIRA_CREATE_DEFAULTS} JSON, ignoring: ${e.message}" }
                return emptyList()
            }
        if (!root.isObject) return emptyList()
        val out = mutableListOf<JiraFieldDescriptor>()
        root.fields().forEach { (fieldId, node) -> out.add(parseDescriptor(fieldId, node)) }
        return out
    }

    private fun parseDescriptor(
        fieldId: String,
        node: JsonNode,
    ): JiraFieldDescriptor {
        val isDescriptor = node.isObject && (node.has("type") || node.has("label"))
        if (isDescriptor) {
            val options = node["options"]?.mapNotNull { it.asText() } ?: emptyList()
            return JiraFieldDescriptor(
                fieldId = fieldId,
                label = node["label"]?.asText()?.ifBlank { null } ?: fieldId,
                type = JiraFieldType.from(node["type"]?.asText()),
                required = node["required"]?.asBoolean() ?: false,
                options = options,
                default = node["default"]?.let { jsonToValue(it) },
            )
        }
        // Legacy bare value → default with an inferred type.
        val type =
            when {
                node.isNumber -> JiraFieldType.NUMBER
                node.isArray -> JiraFieldType.REPOS
                node.isObject && node.has("value") -> JiraFieldType.SELECT
                else -> JiraFieldType.TEXT
            }
        val default = if (type == JiraFieldType.SELECT) node["value"]?.asText() else jsonToValue(node)
        return JiraFieldDescriptor(fieldId, fieldId, type, false, emptyList(), default)
    }

    private fun jsonToValue(node: JsonNode): Any? =
        when {
            node.isNull -> null
            node.isIntegralNumber -> node.asLong()
            node.isNumber -> node.asDouble()
            node.isBoolean -> node.asBoolean()
            node.isTextual -> node.asText()
            node.isArray -> node.map { it.asText() }
            else -> node.asText()
        }

    /** Converts a raw input value into the Jira wire shape for [d]'s type. Empty → null (omitted). */
    fun serialize(
        d: JiraFieldDescriptor,
        raw: Any?,
    ): Any? {
        if (raw == null) return null
        return when (d.type) {
            JiraFieldType.NUMBER ->
                when (raw) {
                    is Long -> raw
                    is Int -> raw.toLong()
                    is Number -> {
                        val d = raw.toDouble()
                        if (d % 1.0 == 0.0) d.toLong() else d
                    }
                    is String -> raw.toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toLong() else it }
                    else -> null
                }
            JiraFieldType.TEXT -> (raw as? String)?.ifBlank { null } ?: raw.toString().ifBlank { null }
            JiraFieldType.SELECT -> {
                val s = (raw as? String)?.ifBlank { null } ?: return null
                mapOf("value" to s)
            }
            JiraFieldType.REPOS -> {
                val list =
                    when (raw) {
                        is List<*> -> raw.mapNotNull { it?.toString()?.ifBlank { null } }
                        is String -> raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        else -> emptyList()
                    }
                if (list.isEmpty()) null else list.map { mapOf("value" to it) }
            }
        }
    }

    /** Extra fields from descriptor defaults only — for silent, non-interactive creations (e.g. Slack). */
    fun defaults(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        for (d in descriptors()) {
            val v = serialize(d, d.default) ?: continue
            out[d.fieldId] = v
        }
        return out
    }

    /**
     * Extra fields for an interactive creation: per descriptor, the submitted value, else its default,
     * else (for `repos`) the [repoFallback]. Throws [IllegalArgumentException] if a required field is empty.
     */
    fun resolve(
        submitted: Map<String, Any?>,
        repoFallback: List<String>,
    ): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        for (d in descriptors()) {
            val rawInput =
                submitted[d.fieldId]
                    ?: d.default
                    ?: if (d.type == JiraFieldType.REPOS) repoFallback else null
            val serialized = serialize(d, rawInput)
            if (serialized == null) {
                require(!d.required) { "${d.label} is required" }
                continue
            }
            out[d.fieldId] = serialized
        }
        return out
    }
}
