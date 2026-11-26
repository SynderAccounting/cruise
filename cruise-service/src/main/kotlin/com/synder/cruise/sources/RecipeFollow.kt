package com.synder.cruise.sources

/** Another recipe loaded on the id at [id] — a template — as a source of its own. */
data class RecipeFollow(
    val recipe: String,
    val id: String,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("recipe" to recipe, "id" to id)
}
