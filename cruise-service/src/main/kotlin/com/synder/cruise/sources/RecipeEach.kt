package com.synder.cruise.sources

/** A step made once for each item of the list at [within] — an earlier answer's path — at most [max] times. */
data class RecipeEach(
    val within: String,
    val max: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("in" to within, "max" to max)
}
