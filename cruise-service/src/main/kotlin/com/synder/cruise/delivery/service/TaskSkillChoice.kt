package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.service.SkillPhases
import java.util.UUID

/**
 * A task's choice of a phase's skills: the phase's switch ([DeliveryTask.skillPhases]) and the skills of the project's
 * offer it turns off ([DeliveryTask.skippedSkills]). The task card's rule says when it may change: never for a phase the
 * task skips, nor for one done — before the task's current phase in its phases, or any phase of a task that is DONE — nor
 * for the current phase while it runs; the current phase waiting for approval or failed, and the phases ahead, may.
 */
object TaskSkillChoice {
    /** Why [task]'s choice of [phase]'s skills cannot change now, in a sentence the card shows; null when it can. */
    fun refusal(
        task: DeliveryTask,
        phase: DeliveryPhase,
    ): String? {
        val title = SkillPhases.titleOf(phase)
        val phases = task.phasesList()
        return when {
            phase !in phases -> "This task skips $title"
            task.phase == DeliveryPhase.DONE || phases.indexOf(phase) < phases.indexOf(task.phase) -> "$title is done: its skills cannot change now"
            phase == task.phase && task.phaseStatus == PhaseStatus.RUNNING -> "$title is running: its skills cannot change now"
            else -> null
        }
    }

    /**
     * [skipped] as [phase] may turn them off: each one a skill [given] — the project's for the phase — offers. One the project
     * requires, or one it does not give the phase, is refused ([IllegalArgumentException]), saying which.
     */
    fun checked(
        phase: DeliveryPhase,
        skipped: List<UUID>,
        given: List<MappedSkill>,
    ): Set<UUID> {
        val title = SkillPhases.titleOf(phase)
        require(skipped.isEmpty() || given.isNotEmpty()) { "The project gives $title no skill, so there is none to turn off" }
        val byId = given.associateBy { it.skillId }
        for (id in skipped) {
            val skill =
                byId[id] ?: throw IllegalArgumentException("A skill turned off is not one the project offers in $title now: read the task again")
            require(skill.mode == SkillMode.OFFER) { "${skill.name} is required by the project in $title" }
        }
        return skipped.toSet()
    }

    /** Of [given], the project's skills of a phase, what the phase runs with: those the task turns off ([skipped]) left out. */
    fun kept(
        given: List<MappedSkill>,
        skipped: Set<UUID>,
    ): List<MappedSkill> = given.filterNot { it.mode == SkillMode.OFFER && it.skillId in skipped }
}
