package com.synder.cruise.sources

/**
 * The pace every Tier-1 Figma read keeps to the account's shared budget: one request per [intervalMs] with a token, each read
 * waiting its turn in that token's queue for at most [maxQueueWaitMs]; a 429 waited out [retries] times, for at most
 * [maxRetryWaitMs] each, or [defaultRetryWaitMs] when Figma names no price.
 */
data class FigmaPace(
    val intervalMs: Long,
    val retries: Int,
    val maxRetryWaitMs: Long,
    val defaultRetryWaitMs: Long,
    /**
     * How long a read may wait for its turn in its token's queue — from one interval to an hour ([MAX_QUEUE_WAIT_MS]). A read
     * whose turn is further off fails at once. Null when the setting leaves it out: a read then waits as long as its turn takes.
     */
    val maxQueueWaitMs: Long? = null,
) {
    // Only what the setting holds: a key it leaves out stays out of a save.
    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>(
            "intervalMs" to intervalMs,
            "retries" to retries,
            "maxRetryWaitMs" to maxRetryWaitMs,
            "defaultRetryWaitMs" to defaultRetryWaitMs,
        ).apply { maxQueueWaitMs?.let { put("maxQueueWaitMs", it) } }

    companion object {
        /** The longest [maxQueueWaitMs] may be: an hour. */
        const val MAX_QUEUE_WAIT_MS = 3_600_000L
    }
}
