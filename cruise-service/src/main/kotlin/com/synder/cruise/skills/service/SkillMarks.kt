package com.synder.cruise.skills.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.dto.SkillMarkRequest

/**
 * The marks an organization's managers give skills ([SkillMark]), read from a request: a phase suggested must be one a
 * project gives skills to ([SkillPhases.SESSION]) — anything else is refused, saying which.
 */
object SkillMarks {
    /** How much of a refused value a refusal repeats. */
    private const val SHOWN = 60

    /** An install's [marks] by the skill's name in lower case; a skill named twice gets its last. Refused for a mark that names no skill. */
    fun byName(marks: List<SkillMarkRequest?>?): Map<String, SkillMark> =
        marks.orEmpty().filterNotNull().associate { mark ->
            val skill =
                mark.skill?.trim()?.takeIf { it.isNotEmpty() } ?: throw SkillRefusal.badMark("A mark names no skill: give each its skill's name")
            skill.lowercase() to SkillMark(needsTests = mark.needsTests == true, suggestedPhases = phasesOf(mark.suggestedPhases))
        }

    /** [names] as the phases they name, once each and in phase order; refused for a name no phase a skill goes to has. */
    fun phasesOf(names: List<String?>?): List<DeliveryPhase> =
        names
            .orEmpty()
            .filterNotNull()
            .map { name ->
                SkillPhases.SESSION.firstOrNull { it.name == name.trim().uppercase() }
                    ?: throw SkillRefusal.badMark(
                        "${name.take(SHOWN)} is not a phase a skill is suggested for: skills go to Research, Design, Plan, Implement and Review",
                    )
            }.distinct()
            .sortedBy { it.ordinal }
}
