package com.synder.cruise.sources.collector.service

import com.synder.cruise.sources.PhaseReadingConfig

/** Which phases read the snapshot besides the Jira excerpt — [setting] is how `sources.phases` names it. */
enum class PhaseReadMode(
    val setting: String,
) {
    OFF(PhaseReadingConfig.OFF),
    PER_TASK(PhaseReadingConfig.PER_TASK),
    ALL(PhaseReadingConfig.ALL),
}
