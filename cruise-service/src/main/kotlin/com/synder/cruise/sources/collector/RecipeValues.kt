package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.LongNode
import com.fasterxml.jackson.databind.node.TextNode
import com.synder.cruise.sources.RecipeTemplates
import com.synder.cruise.sources.render.JsonMarkdown

/**
 * What a recipe's placeholders stand for during one load: `{id}`, a path into an answer kept so far
 * (`{job.account.id}`), the item of an `each` (`{each.id}`), the first of alternatives that has a value (`{a|b}`).
 */
internal class RecipeValues(
    private val id: String,
    private val answers: Map<String, JsonNode>,
    private val item: JsonNode?,
) {
    /** The node at [reference] — anything, a list included — or null when nothing is there. */
    fun node(reference: String): JsonNode? {
        if (reference == "id") return TextNode(id)
        val parts = reference.split('.')
        var node: JsonNode? = if (parts[0] == "each") item else answers[parts[0]]
        for (part in parts.drop(1)) {
            node = node?.let { parent -> if (parent.isArray) part.toIntOrNull()?.let { index -> parent.get(index) } else parent.get(part) }
        }
        return node?.takeIf { JsonMarkdown.present(it) }
    }

    /** The first alternative of [placeholder] that holds a value — one value, not a list or an object. */
    fun value(placeholder: String): JsonNode? =
        placeholder.split('|').map { it.trim() }.firstNotNullOfOrNull { reference -> node(reference)?.takeIf { !it.isContainerNode } }

    /** The first alternative of [placeholder] that holds anything, a list or an object too: what a body value that is one placeholder takes. */
    fun whole(placeholder: String): JsonNode? = placeholder.split('|').map { it.trim() }.firstNotNullOfOrNull { node(it) }

    /** [template] with every placeholder filled — each value through [encode] — or null when one has no value. */
    fun text(
        template: String,
        encode: (String) -> String = { it },
    ): String? {
        var missing = false
        val filled =
            RecipeTemplates.PLACEHOLDER.replace(template) { match ->
                value(match.groupValues[1])?.let { encode(text(it)) } ?: "".also { missing = true }
            }
        return filled.takeUnless { missing }
    }

    /** The first placeholder of [template] that has no value, or null when every one has. */
    fun missing(template: String): String? =
        RecipeTemplates.PLACEHOLDER
            .findAll(template)
            .map { it.groupValues[1] }
            .firstOrNull { value(it) == null }

    /** The first placeholder of a body's strings that has no value, or null — a string that is one placeholder may take a list or an object. */
    fun missingIn(body: JsonNode): String? =
        when {
            body.isTextual -> {
                val single = WHOLE.matchEntire(body.asText())?.groupValues?.get(1)
                if (single != null) single.takeIf { whole(it) == null } else missing(body.asText())
            }
            body.isContainerNode -> body.firstNotNullOfOrNull { missingIn(it) }
            else -> null
        }

    /** [template] for a person: a placeholder with no value reads `?`. */
    fun title(template: String): String = RecipeTemplates.PLACEHOLDER.replace(template) { match -> value(match.groupValues[1])?.let(::text) ?: "?" }

    /**
     * [body] with its placeholders filled: a string that is one placeholder takes what it names as JSON — a value, a list
     * or an object; the id a number when it is all digits — and one inside a longer string is filled as text. Null when
     * one has no value.
     */
    fun json(body: JsonNode): JsonNode? =
        when {
            body.isTextual -> {
                val single = WHOLE.matchEntire(body.asText())?.groupValues?.get(1)
                when {
                    single == "id" -> if (NUMBER.matches(id)) LongNode(id.toLong()) else TextNode(id)
                    // deepCopy's type is inferred from the other branches' (ValueNode) unless it is named
                    single != null -> whole(single)?.deepCopy<JsonNode>()
                    else -> text(body.asText())?.let(::TextNode)
                }
            }
            body.isObject -> {
                val copy = JsonNodeFactory.instance.objectNode()
                for ((key, value) in body.properties()) copy.set<JsonNode>(key, json(value) ?: return null)
                copy
            }
            body.isArray -> {
                val copy = JsonNodeFactory.instance.arrayNode()
                for (value in body) copy.add(json(value) ?: return null)
                copy
            }
            else -> body
        }

    private fun text(node: JsonNode): String = if (node.isNumber) node.decimalValue().toPlainString() else node.asText()

    private companion object {
        val WHOLE = Regex("""\{([^{}]*)}""")
        val NUMBER = Regex("""-?\d{1,18}""")
    }
}
