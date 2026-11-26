package com.synder.cruise.sources

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import java.net.URI

/**
 * Reads one connector's JSON configuration strictly. Every key it asks for must be there, of the right kind and in range,
 * and a key it never asked for is a mistake: stored, a typo would be ignored without a word. It collects every problem
 * before failing, so one save names them all.
 *
 * The values a read answers while problems are piling up are placeholders nobody uses: [read] throws at the end.
 */
internal class ConfigReader private constructor(
    private val node: JsonNode,
    private val path: String,
    private val problems: MutableList<String>,
) {
    private val asked = mutableSetOf<String>()

    fun text(name: String): String {
        val value = field(name) ?: return ""
        if (!value.isTextual || value.asText().isBlank()) {
            problem(name, "must be a non-empty string")
            return ""
        }
        return value.asText().trim()
    }

    /** An absolute http(s) address, trailing slashes trimmed so a path appended to it never doubles one. */
    fun url(name: String): String {
        val raw = text(name)
        if (raw.isEmpty()) return raw
        val uri = runCatching { URI(raw) }.getOrNull()
        val absolute = uri != null && uri.scheme in HTTP_SCHEMES && !uri.host.isNullOrBlank() && uri.query == null && uri.fragment == null
        if (!absolute) problem(name, "must be an absolute http(s) URL without a query, like https://api.example.com")
        return raw.trimEnd('/')
    }

    /** A template that uses exactly [placeholders] — `{org}`, `{repo}` — and no other. */
    fun template(
        name: String,
        placeholders: Set<String>,
    ): String {
        val raw = text(name)
        if (raw.isEmpty()) return raw
        val used = PLACEHOLDER.findAll(raw).map { it.groupValues[1] }.toSet()
        if (used != placeholders) {
            problem(name, "must use ${placeholders.joinToString(" and ") { "{$it}" }}, and no other placeholder")
        }
        return raw
    }

    fun matching(
        name: String,
        pattern: Regex,
        example: String,
    ): String {
        val raw = text(name)
        if (raw.isNotEmpty() && !pattern.matches(raw)) problem(name, "must look like $example")
        return raw
    }

    /** As [matching], or empty: a string left empty names nothing, and its reader goes without it. */
    fun matchingOrEmpty(
        name: String,
        pattern: Regex,
        example: String,
    ): String {
        val value = field(name) ?: return ""
        if (!value.isTextual) {
            problem(name, "must be a string")
            return ""
        }
        val raw = value.asText().trim()
        if (raw.isNotEmpty() && !pattern.matches(raw)) problem(name, "must look like $example, or be empty")
        return raw
    }

    /** One of [allowed], spelled exactly. */
    fun oneOf(
        name: String,
        allowed: Set<String>,
    ): String {
        val raw = text(name)
        if (raw.isNotEmpty() && raw !in allowed) problem(name, "must be one of ${allowed.joinToString(", ")}")
        return raw
    }

    /** A regular expression whose first group is the id a match yields. */
    fun pattern(name: String): String {
        val raw = text(name)
        if (raw.isEmpty()) return raw
        val regex = runCatching { Regex(raw) }.getOrNull()
        when {
            regex == null -> problem(name, "must be a regular expression")
            regex.toPattern().matcher("").groupCount() < 1 -> problem(name, "must capture the id in a group")
        }
        return raw
    }

    fun bool(name: String): Boolean {
        val value = field(name) ?: return false
        if (!value.isBoolean) {
            problem(name, "must be true or false")
            return false
        }
        return value.asBoolean()
    }

    fun int(
        name: String,
        range: IntRange,
    ): Int {
        val value = field(name) ?: return range.first
        if (!value.isInt || value.asInt() !in range) {
            problem(name, "must be a whole number from ${range.first} to ${range.last}")
            return range.first
        }
        return value.asInt()
    }

    fun long(
        name: String,
        range: LongRange,
    ): Long {
        val value = field(name) ?: return range.first
        if (!value.isIntegralNumber || !value.canConvertToLong() || value.asLong() !in range) {
            problem(name, "must be a whole number from ${range.first} to ${range.last}")
            return range.first
        }
        return value.asLong()
    }

    /** A nested object, read by [read]. A missing one is one problem, not one for every key it should have held. */
    fun <T> obj(
        name: String,
        read: ConfigReader.() -> T,
    ): T {
        val value = field(name)
        val usable = value != null && value.isObject
        if (value != null && !usable) problem(name, "must be an object")
        val child = ConfigReader(if (usable) value!! else EMPTY, qualified(name), if (usable) problems else mutableListOf())
        return child.read().also { child.finish() }
    }

    /** A list of objects, each read by [read] under `name[i]` — every problem in every one of them named by that path. */
    fun <T> list(
        name: String,
        read: ConfigReader.() -> T,
    ): List<T> {
        val value = field(name) ?: return emptyList()
        if (!value.isArray) {
            problem(name, "must be a list")
            return emptyList()
        }
        return value.mapIndexedNotNull { index, item ->
            val element = "$name[$index]"
            if (!item.isObject) {
                problem(element, "must be an object")
                null
            } else {
                val child = ConfigReader(item, qualified(element), problems)
                child.read().also { child.finish() }
            }
        }
    }

    /** [name] read by [read] when it is there; null, and no problem, when it is left out. */
    fun <T> optional(
        name: String,
        read: ConfigReader.(String) -> T,
    ): T? {
        asked += name
        val value = node.get(name)
        if (value == null || value.isNull) return null
        return read(name)
    }

    /** The names of an object's keys, each read by [read] under `name.key` — a map in the order it was written. */
    fun <T> map(
        name: String,
        read: ConfigReader.(String) -> T,
    ): Map<String, T> {
        val value = field(name) ?: return emptyMap()
        if (!value.isObject) {
            problem(name, "must be an object")
            return emptyMap()
        }
        val child = ConfigReader(value, qualified(name), problems)
        val values = linkedMapOf<String, T>()
        value.fieldNames().forEach { key -> values[key] = child.read(key) }
        child.finish()
        return values
    }

    /** A list of non-empty strings. */
    fun texts(name: String): List<String> {
        val value = field(name) ?: return emptyList()
        if (!value.isArray || value.any { !it.isTextual || it.asText().isBlank() }) {
            problem(name, "must be a list of non-empty strings")
            return emptyList()
        }
        return value.map { it.asText().trim() }
    }

    /** The JSON at [name] as it is: for a value the connector sends on, like a request body. */
    fun json(name: String): JsonNode = field(name) ?: EMPTY

    /** Problem added for [name]; for checks a reader makes across several of its values. */
    fun problem(
        name: String,
        what: String,
    ) {
        problems += "${qualified(name)} $what"
    }

    private fun field(name: String): JsonNode? {
        asked += name
        val value = node.get(name)
        if (value == null || value.isNull) {
            problem(name, "is missing")
            return null
        }
        return value
    }

    private fun finish() {
        node
            .fieldNames()
            .asSequence()
            .filter { it !in asked }
            .forEach { problems += "${qualified(it)} is not a setting of this connector" }
    }

    private fun qualified(name: String): String = if (path.isEmpty()) name else "$path.$name"

    companion object {
        private val HTTP_SCHEMES = setOf("http", "https")
        private val PLACEHOLDER = Regex("""\{([^{}]*)}""")
        private val EMPTY: JsonNode = JsonNodeFactory.instance.objectNode()

        /** [json] read by [read], or a [SourceConfigException] naming every problem, prefixed with [key]. */
        fun <T> read(
            key: String,
            json: String,
            mapper: ObjectMapper,
            read: ConfigReader.() -> T,
        ): T {
            val root = runCatching { mapper.readTree(json) }.getOrNull()
            if (root == null || !root.isObject) throw SourceConfigException("$key must be a JSON object")
            val problems = mutableListOf<String>()
            val reader = ConfigReader(root, "", problems)
            val result = reader.read()
            reader.finish()
            if (problems.isNotEmpty()) throw SourceConfigException("$key: ${problems.joinToString("; ")}")
            return result
        }
    }
}
