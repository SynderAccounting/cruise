package com.synder.cruise.delivery.engine

/** One run's raw output as its log, line by line ([AgentEngine.outputFormat]). */
fun interface OutputFormat {
    /** One raw stdout line → readable log text; "" when there is nothing to log for it yet, or at all. */
    fun line(rawLine: String): String

    /** The output is over: what was still being held for a later line, "" when nothing was. */
    fun end(): String = ""
}
