package com.synder.cruise.sources

/**
 * Lines a collection takes by itself: those of each source of the data API's recipe [with] the ticket links to — a job, for
 * a job's lines — at most [max] in a snapshot. A recipe the data API does not have, or the data API off, takes none.
 */
data class LogPreload(
    val with: String,
    val max: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("with" to with, "max" to max)
}
