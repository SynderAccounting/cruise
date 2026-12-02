package com.synder.cruise.delivery.domain

import java.util.UUID

/**
 * The skills a task turns off of its phases ([DeliveryTask.skippedSkills]): entries `PHASE:skill id`, comma-separated, as
 * `PLAN:6f1c…,PLAN:0b9e…`. An entry that names no phase or no id is left out when read; an id of a skill that no longer
 * exists reads as it is and matches no skill.
 */
object SkippedSkills {
    /** The skills [csv] turns off, by phase, in phase order; phases with none are not there. */
    fun of(csv: String): Map<DeliveryPhase, List<UUID>> =
        csv
            .split(",")
            .asSequence()
            .map { it.trim() }
            .mapNotNull(::entryOf)
            .distinct()
            .groupBy({ it.first }, { it.second })
            .toSortedMap(compareBy { it.ordinal })

    /** The skills [csv] turns off in [phase]. */
    fun inPhase(
        csv: String,
        phase: DeliveryPhase,
    ): Set<UUID> = of(csv)[phase].orEmpty().toSet()

    /** [csv] with [phase]'s skills turned off made [skills] — none: the phase runs with its project's choice. */
    fun with(
        csv: String,
        phase: DeliveryPhase,
        skills: Collection<UUID>,
    ): String =
        (of(csv) + (phase to skills.distinct()))
            .toSortedMap(compareBy { it.ordinal })
            .flatMap { (p, ids) -> ids.map { "${p.name}:$it" } }
            .joinToString(",")

    private fun entryOf(entry: String): Pair<DeliveryPhase, UUID>? {
        val phase = DeliveryPhase.entries.firstOrNull { it.name == entry.substringBefore(':') } ?: return null
        val id = runCatching { UUID.fromString(entry.substringAfter(':')) }.getOrNull() ?: return null
        return phase to id
    }
}
