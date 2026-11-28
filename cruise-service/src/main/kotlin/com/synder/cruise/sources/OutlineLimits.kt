package com.synder.cruise.sources

/** How deep a frame's text outline goes, and how many lines it may run to. */
data class OutlineLimits(
    val maxDepth: Int,
    val maxLines: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("maxDepth" to maxDepth, "maxLines" to maxLines)
}
