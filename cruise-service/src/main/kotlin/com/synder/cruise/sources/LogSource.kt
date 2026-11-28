package com.synder.cruise.sources

/**
 * One kind of log lines an agent may ask for: those of one id ([id] is what it looks like) in [logGroup], found by
 * [query] — `{id}` and `{limit}` filled in — over the window [window] reads from the data API.
 */
data class LogSource(
    val title: String,
    val logGroup: String,
    val id: String,
    val query: String,
    val window: LogWindow,
    /** Left out, the lines are only ever asked for; given, a collection takes them for the ticket's links of one recipe. */
    val preload: LogPreload? = null,
) {
    val idRegex: Regex by lazy { Regex(id) }

    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>("title" to title, "logGroup" to logGroup, "id" to id, "query" to query, "window" to window.toJson()).apply {
            preload?.let { put("preload", it.toJson()) }
        }
}
