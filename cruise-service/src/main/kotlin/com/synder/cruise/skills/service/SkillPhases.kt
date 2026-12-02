package com.synder.cruise.skills.service

import com.synder.cruise.delivery.domain.DeliveryPhase

/** The phases skills belong to. */
object SkillPhases {
    /** The phases a session runs, which a project gives skills to, in order. */
    val SESSION: List<DeliveryPhase> =
        listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW)

    /** The analysis and implementation phases: a new task runs these with their skills on, where the project maps some. */
    val NEW_TASK: List<DeliveryPhase> = listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)

    /** [phase] as the pages name it: "Research". */
    fun titleOf(phase: DeliveryPhase): String = phase.name.lowercase().replaceFirstChar { it.uppercase() }
}
