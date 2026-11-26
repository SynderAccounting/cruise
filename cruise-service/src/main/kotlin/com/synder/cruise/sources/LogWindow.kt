package com.synder.cruise.sources

/**
 * The window a log query runs over: from [start] to [end] — paths into the answer of the data API's GET [api] — with
 * [padSeconds] after the end; without an end, the first [openMinutes] from the start. No start, no query.
 */
data class LogWindow(
    val api: String,
    val start: String,
    val end: String,
    val padSeconds: Int,
    val openMinutes: Int,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf("api" to api, "start" to start, "end" to end, "padSeconds" to padSeconds, "openMinutes" to openMinutes)
}
