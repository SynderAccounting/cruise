package com.synder.cruise.sources

import com.fasterxml.jackson.databind.JsonNode

/**
 * One call of a recipe: `GET /jobs/{id}` or `POST /accounts/query` with its [body], and the [query] parameters.
 * Its answer is the section [title] of the source's file, [about] the sentence under it; [name] keeps the answer for the
 * steps after it. An [optional] step that fails is a note, not a failure of the source; one with [each] is made once per
 * item of an earlier answer, up to its max.
 */
data class RecipeStep(
    val title: String,
    val call: String,
    val about: String?,
    val query: Map<String, String>,
    val body: JsonNode?,
    val name: String?,
    val optional: Boolean,
    val each: RecipeEach?,
) {
    val method: String get() = call.substringBefore(' ').trim()
    val path: String get() = call.substringAfter(' ', "").trim()

    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>("title" to title, "call" to call).apply {
            about?.let { put("about", it) }
            if (query.isNotEmpty()) put("query", query)
            body?.let { put("body", it) }
            name?.let { put("as", it) }
            if (optional) put("optional", true)
            each?.let { put("each", it.toJson()) }
        }
}
