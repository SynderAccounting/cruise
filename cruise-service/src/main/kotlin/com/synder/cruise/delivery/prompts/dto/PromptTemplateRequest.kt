package com.synder.cruise.delivery.prompts.dto

import com.synder.cruise.delivery.prompts.PromptTemplateConflict

/**
 * `PUT /api/prompts/{key}?level=` — `{ body, baseVersion? }`. [baseVersion] is the level's own version the editor started
 * from — null when the level had no text of its own (no row, or a reset). Given, and the level's own version is another one
 * by now, the save is refused 409 `PROMPT_CONFLICT` ([PromptTemplateConflict]). Left out (an older client), it is not
 * checked. [baseVersionGiven] tells the two nulls apart.
 */
data class PromptTemplateRequest(
    val body: String?,
    val baseVersion: Int?,
    val baseVersionGiven: Boolean,
) {
    /** What the save is checked against: none when the request left [baseVersion] out. */
    val base: BaseVersion? get() = if (baseVersionGiven) BaseVersion(baseVersion) else null

    companion object {
        /** The request body as JSON gave it: a map, the one shape that keeps "null" apart from "left out". */
        fun of(json: Map<String, Any?>): PromptTemplateRequest {
            val body = json["body"]
            require(body == null || body is String) { "body must be the prompt's text" }
            return PromptTemplateRequest(body as String?, baseVersionOf(json["baseVersion"]), "baseVersion" in json)
        }

        /** A version as a request gives it — a JSON number, or the text of a query parameter; blank or "null" is none. */
        fun baseVersionOf(raw: Any?): Int? =
            when (raw) {
                null -> null
                is Number ->
                    raw.toInt().takeIf { it.toDouble() == raw.toDouble() }
                        ?: throw IllegalArgumentException("baseVersion must be a whole number")
                is String ->
                    raw.trim().takeUnless { it.isEmpty() || it == "null" }?.let {
                        requireNotNull(
                            it.toIntOrNull(),
                        ) { "baseVersion must be a whole number" }
                    }
                else -> throw IllegalArgumentException("baseVersion must be a whole number")
            }
    }
}
