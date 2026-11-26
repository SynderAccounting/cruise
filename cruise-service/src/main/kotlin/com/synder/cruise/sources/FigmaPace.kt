package com.synder.cruise.sources

/**
 * The pace every Tier-1 Figma read keeps to the account's shared budget: one request per [intervalMs]; a 429 waited out
 * [retries] times, for at most [maxRetryWaitMs] each, or [defaultRetryWaitMs] when Figma names no price.
 */
data class FigmaPace(
    val intervalMs: Long,
    val retries: Int,
    val maxRetryWaitMs: Long,
    val defaultRetryWaitMs: Long,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "intervalMs" to intervalMs,
            "retries" to retries,
            "maxRetryWaitMs" to maxRetryWaitMs,
            "defaultRetryWaitMs" to defaultRetryWaitMs,
        )
}
