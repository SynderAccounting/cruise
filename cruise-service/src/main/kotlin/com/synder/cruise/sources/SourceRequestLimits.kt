package com.synder.cruise.sources

/**
 * How many more sources one run — a phase's attempt — may ask the collector to load into its task's snapshot, and how many
 * fresh snapshots it may ask for: [refreshesPerRun] left out of the setting is [DEFAULT_REFRESHES_PER_RUN].
 */
data class SourceRequestLimits(
    val perExecution: Int,
    val refreshesPerRun: Int? = null,
) {
    /** Fresh snapshots one run may ask for. */
    val refreshes: Int get() = refreshesPerRun ?: DEFAULT_REFRESHES_PER_RUN

    // Only what the setting holds: a key the seed does not carry would make every saved setting differ from its seed.
    internal fun toJson(): Map<String, Any> =
        linkedMapOf<String, Any>("perExecution" to perExecution).apply { refreshesPerRun?.let { put("refreshesPerRun", it) } }

    companion object {
        const val DEFAULT_REFRESHES_PER_RUN = 2
    }
}
