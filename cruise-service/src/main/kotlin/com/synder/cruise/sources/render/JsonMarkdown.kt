package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.node.MissingNode

/**
 * Any JSON answer as markdown, for people and for the phase agents — the generic half of the analyst agent's
 * renderer, without its knowledge of any one service. An object becomes a field table, a list of flat records a
 * table, and anything nested a YAML-like block: `key: value` one per line, nested by indentation, empty values left out.
 * JSON that arrives inside a string is unpacked the same way. No raw JSON is kept.
 */
class JsonMarkdown(
    private val limits: JsonLimits,
) {
    /** Any answer: a page of records with its count, an object as a field table and blocks, a list, a value. */
    fun render(value: JsonNode?): List<String> {
        val node = unpack(value)
        if (node.isObject && node.path("content").isArray && node.has("totalElements")) {
            val content = node["content"].toList()
            val page = node.path("pageable")
            var head = "_${content.size} of ${scalar(node["totalElements"])}"
            if (page.isObject && present(page["pageSize"])) head += " — page ${scalar(page["pageNumber"])}, ${scalar(page["pageSize"])} per page"
            return listOf("$head._", "") + records(content)
        }
        if (node.isArray) return records(node.toList())
        if (node.isObject) {
            val entries = node.properties().filter { present(it.value) }.map { it.key to it.value }
            val flat = entries.filter { !unpack(it.second).isContainerNode }
            val lines = fieldRows(flat).toMutableList()
            for ((key, item) in entries.map { it.first to unpack(it.second) }.filter { it.second.isContainerNode }) {
                lines += listOf("", "**$key**", "") + if (item.isArray) records(item.toList()) else block(item)
            }
            return lines.ifEmpty { listOf(EMPTY) }
        }
        if (node.isTextual && '\n' in node.asText()) return listOf("```text") + clip(node.asText()).lines() + "```"
        return if (present(node)) listOf(scalar(node)) else listOf(EMPTY)
    }

    /** [value] as a YAML-like block. */
    fun block(value: JsonNode?): List<String> {
        val lines = yamlLines(value)
        return if (lines.isEmpty()) listOf(EMPTY) else listOf("```yaml") + lines + "```"
    }

    fun yamlLines(
        value: JsonNode?,
        indent: Int = 0,
    ): List<String> {
        val pad = "  ".repeat(indent)
        val node = unpack(value)
        val lines = mutableListOf<String>()
        when {
            node.isObject ->
                for ((key, raw) in node.properties()) {
                    val item = unpack(raw)
                    when {
                        !present(item) -> continue
                        item.isContainerNode -> yamlLines(item, indent + 1).takeIf { it.isNotEmpty() }?.let { lines += listOf("$pad$key:") + it }
                        multiline(item) -> lines += listOf("$pad$key: |") + clip(item.asText().trim()).lines().map { "$pad  $it" }
                        else -> lines += "$pad$key: ${scalar(item)}"
                    }
                }
            node.isArray -> {
                for (raw in node.take(limits.listItems)) {
                    val item = unpack(raw)
                    when {
                        item.isObject -> {
                            val inner = yamlLines(item, indent + 1)
                            lines += if (inner.isEmpty()) listOf("$pad- {}") else listOf("$pad- ${inner.first().trimStart()}") + inner.drop(1)
                        }
                        item.isArray -> lines += listOf("$pad-") + yamlLines(item, indent + 1)
                        multiline(item) -> lines += listOf("$pad- |") + clip(item.asText().trim()).lines().map { "$pad  $it" }
                        else -> lines += "$pad- ${scalar(item)}"
                    }
                }
                if (node.size() > limits.listItems) lines += "$pad# … ${node.size() - limits.listItems} more not shown"
            }
            present(node) -> lines += "$pad${scalar(node)}"
        }
        return lines
    }

    /** A `| Field | Value |` table of the [rows] whose value is present; nothing when none is. */
    fun fieldRows(rows: List<Pair<String, JsonNode?>>): List<String> {
        val shown = rows.filter { present(it.second) }
        if (shown.isEmpty()) return emptyList()
        return listOf("| Field | Value |", "|---|---|") + shown.map { (name, value) -> "| $name | ${cell(value)} |" }
    }

    private fun records(raw: List<JsonNode>): List<String> {
        val all = raw.map(::unpack)
        if (all.isEmpty()) return listOf("_None._")
        val items = all.take(limits.listItems)
        val columns = if (items.all { it.isObject }) flatColumns(items) else null
        val lines =
            when {
                items.none { it.isContainerNode } -> items.map { "- ${scalar(it)}" }.toMutableList()
                columns != null ->
                    (
                        listOf("| " + columns.joinToString(" | ") + " |", "|" + "---|".repeat(columns.size)) +
                            items.map { row -> "| " + columns.joinToString(" | ") { cell(row[it]) } + " |" }
                    ).toMutableList()
                else ->
                    items
                        .flatMapIndexed { index, item ->
                            val label = if (item.isObject) label(item) else ""
                            listOf("**${index + 1}.${if (label.isEmpty()) "" else " $label"}**", "") + block(item) + ""
                        }.toMutableList()
            }
        if (all.size > items.size) lines += "_… ${all.size - items.size} more not shown._"
        return lines
    }

    /** The columns of a table of these records, or null when one of them does not fit in a table row. */
    private fun flatColumns(rows: List<JsonNode>): List<String>? {
        val columns = mutableListOf<String>()
        for (row in rows) {
            for ((key, raw) in row.properties()) {
                val value = unpack(raw)
                if (value.isObject || (value.isArray && value.any { it.isContainerNode })) return null
                if (value.isTextual && (value.asText().length > MAX_CELL || '\n' in value.asText())) return null
                if (present(value) && key !in columns) columns += key
            }
        }
        return columns.takeIf { it.size in 1..MAX_TABLE_COLUMNS }
    }

    private fun label(item: JsonNode): String {
        limits.labelKeys.firstOrNull { present(item[it]) && !item[it].isContainerNode }?.let { return scalar(item[it]) }
        return listOf("type", "id").firstOrNull { present(item[it]) && !item[it].isContainerNode }?.let { "$it ${scalar(item[it])}" }.orEmpty()
    }

    /** A value as one table cell: a list joined, an object as `key: value` pairs, nothing that breaks the row. */
    fun cell(value: JsonNode?): String {
        val node = unpack(value)
        val text =
            when {
                node.isArray -> node.joinToString(", ") { scalar(it) }
                node.isObject -> node.properties().filter { present(it.value) }.joinToString("; ") { "${it.key}: ${scalar(it.value)}" }
                else -> scalar(node)
            }
        return text.replace("|", "\\|").replace("\n", " ")
    }

    /** One value as text: numbers as written, a string with its whitespace folded unless it has lines, cut at the limit. */
    fun scalar(value: JsonNode?): String =
        when {
            value == null || value.isNull || value.isMissingNode -> ""
            value.isBoolean -> value.asBoolean().toString()
            value.isFloatingPointNumber -> value.decimalValue().toPlainString()
            value.isNumber -> value.asText()
            value.isTextual ->
                value.asText().let {
                    if ('\n' in
                        it
                    ) {
                        clip(it)
                    } else {
                        clip(it.split(WHITESPACE).filter(String::isNotEmpty).joinToString(" "))
                    }
                }
            else -> clip(value.toString())
        }

    fun clip(
        text: String,
        limit: Int = limits.stringChars,
    ): String = if (text.length <= limit) text else "${text.take(limit)} … (${text.length - limit} more characters)"

    private fun multiline(node: JsonNode): Boolean = node.isTextual && '\n' in node.asText().trim()

    companion object {
        const val EMPTY = "_Empty._"
        private const val MAX_TABLE_COLUMNS = 9

        /** A longer value makes the records a list of blocks instead of a table, so nothing is cut. */
        private const val MAX_CELL = 120
        private val WHITESPACE = Regex("\\s+")

        /** How the connectors read JSON: numbers kept as written — `10.50` stays `10.50` — not rounded through a double. */
        val MAPPER: ObjectMapper =
            JsonMapper
                .builder()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .build()

        /** A string holding a JSON object or list, parsed; anything else as it is. */
        fun unpack(value: JsonNode?): JsonNode {
            if (value == null) return MissingNode.getInstance()
            if (!value.isTextual) return value
            val text = value.asText().trim()
            if (text.length < 2 || text.first() !in "{[" || text.last() != (if (text.first() == '{') '}' else ']')) return value
            return runCatching { MAPPER.readTree(text) }.getOrNull()?.takeIf { it.isContainerNode } ?: value
        }

        /** Not null, and not an empty string, list or object. */
        fun present(value: JsonNode?): Boolean =
            value != null &&
                !value.isNull &&
                !value.isMissingNode &&
                !(value.isTextual && value.asText().isEmpty()) &&
                !(value.isContainerNode && value.isEmpty)

        /** [text] cut at [limit] characters, saying how long it ran. */
        fun cap(
            text: String,
            limit: Int,
        ): String = if (text.length <= limit) text else text.take(limit) + "\n\n_… cut: the page ran to ${text.length} characters._\n"
    }
}
