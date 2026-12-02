package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase

/** Phases as a skill's row keeps them ([Skill.suggestedPhases]): their names, comma-separated, in phase order. */
object PhaseList {
    /** The phases [text] names, once each and in phase order; a name no phase has is left out. */
    fun of(text: String): List<DeliveryPhase> =
        text
            .split(',')
            .map { it.trim() }
            .mapNotNull { name -> DeliveryPhase.entries.firstOrNull { it.name == name } }
            .distinct()
            .sortedBy { it.ordinal }

    /** [phases] as a row keeps them. */
    fun textOf(phases: Collection<DeliveryPhase>): String = phases.distinct().sortedBy { it.ordinal }.joinToString(",") { it.name }
}
