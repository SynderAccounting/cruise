package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.dto.FoundSkillResponse

/** A skill a preview found, as the preview lists it ([FoundSkillResponse]). */
object FoundSkills {
    /** [scanned] as it would be kept, with [mark]: the one its row has when an update keeps it, none for a skill new to the collection. */
    fun of(
        scanned: ScannedSkill,
        mark: SkillMark,
    ): FoundSkillResponse {
        val state = SkillState.of(scanned)
        return FoundSkillResponse(
            name = scanned.name,
            description = scanned.description,
            path = state.path,
            hasScripts = scanned.hasScripts,
            needsTests = mark.needsTests,
            status = state.status,
            error = state.error,
            suggestedPhases = mark.suggestedPhases,
        )
    }
}
