package com.synder.cruise.sources

/**
 * How many times a connector sends a request a second attempt could change, and the pause before the next one — which
 * grows with each attempt ([com.synder.cruise.integration.RetryHelper]).
 */
data class RetryPolicy(
    val attempts: Int,
    val delayMs: Long,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("attempts" to attempts, "delayMs" to delayMs)

    internal companion object {
        fun read(reader: ConfigReader): RetryPolicy =
            RetryPolicy(
                attempts = reader.int("attempts", 1..10),
                delayMs = reader.long("delayMs", 0L..60_000L),
            )
    }
}
