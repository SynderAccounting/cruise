package com.synder.cruise.sources

/** Which links are sources of [recipe]: a regular expression found in a link, whose first group is the id. */
data class RecipeLink(
    val recipe: String,
    val match: String,
) {
    val regex: Regex by lazy { Regex(match) }

    internal fun toJson(): Map<String, Any> = linkedMapOf("recipe" to recipe, "match" to match)
}
