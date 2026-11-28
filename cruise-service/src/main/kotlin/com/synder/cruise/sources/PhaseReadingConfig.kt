package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Whether the phases read the snapshot of a task's sources besides the Jira excerpt: [read] `off` — none does, as
 * before; `per-task` — the tasks someone switched on; `all` — every task. A phase that would read a snapshot the task
 * does not have yet waits up to [waitSeconds] for one to be collected, then reads the excerpt — ten minutes at most, well
 * inside the half hour a start may take to prepare before the watchdog gives up on it.
 */
data class PhaseReadingConfig(
    val read: String,
    val waitSeconds: Int,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("read" to read, "waitSeconds" to waitSeconds)

    companion object {
        const val OFF = "off"
        const val PER_TASK = "per-task"
        const val ALL = "all"
        val MODES: Set<String> = linkedSetOf(OFF, PER_TASK, ALL)
        const val MAX_WAIT_SECONDS = 600

        internal fun parse(
            json: String,
            mapper: ObjectMapper,
        ): PhaseReadingConfig =
            ConfigReader.read(SourceSettingKeys.PHASES, json, mapper) {
                PhaseReadingConfig(read = oneOf("read", MODES), waitSeconds = int("waitSeconds", 0..MAX_WAIT_SECONDS))
            }
    }
}
