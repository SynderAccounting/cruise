package com.synder.cruise.sources

/**
 * How much a log query may take: a window of at most [windowMinutes] — a longer one is not queried at all — [lines] lines
 * of at most [lineChars] each, a file of [fileChars], [timeoutSeconds] before a query still running is stopped, and
 * [perExecution] queries a run may ask for.
 */
data class LogLimits(
    val windowMinutes: Int,
    val lines: Int,
    val lineChars: Int,
    val fileChars: Int,
    val timeoutSeconds: Int,
    val perExecution: Int,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "windowMinutes" to windowMinutes,
            "lines" to lines,
            "lineChars" to lineChars,
            "fileChars" to fileChars,
            "timeoutSeconds" to timeoutSeconds,
            "perExecution" to perExecution,
        )
}
