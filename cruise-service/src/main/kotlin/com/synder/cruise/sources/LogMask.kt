package com.synder.cruise.sources

/** What a log line has replaced before it is kept: a regular expression, and its replacement — `$1` for a group. */
data class LogMask(
    val match: String,
    val replace: String,
) {
    val regex: Regex by lazy { Regex(match) }

    internal fun toJson(): Map<String, Any> = linkedMapOf("match" to match, "replace" to replace)
}
