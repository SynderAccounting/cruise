package com.synder.cruise.sources

/** How long a read design is kept in memory, and how many are kept at most. */
data class DesignCacheLimits(
    val ttlMinutes: Int,
    val maxEntries: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("ttlMinutes" to ttlMinutes, "maxEntries" to maxEntries)
}
