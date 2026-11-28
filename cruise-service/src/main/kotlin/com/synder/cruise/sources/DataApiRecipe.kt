package com.synder.cruise.sources

/**
 * The calls that make up one kind of source — a job, an account — in order: each step's answer may be kept under
 * a name for the steps after it. [id] is what an id of this kind looks like, matched whole before it goes anywhere near a
 * path; [preload] is how many of the ticket's links of this kind a snapshot loads; [follow] loads another recipe on an
 * id an answer holds, as a source of its own.
 */
data class DataApiRecipe(
    val title: String,
    val id: String,
    val preload: Int,
    val steps: List<RecipeStep>,
    val follow: List<RecipeFollow>,
) {
    val idRegex: Regex by lazy { Regex(id) }

    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>("title" to title, "id" to id, "preload" to preload, "steps" to steps.map { it.toJson() }).apply {
            if (follow.isNotEmpty()) put("follow", follow.map { it.toJson() })
        }
}
