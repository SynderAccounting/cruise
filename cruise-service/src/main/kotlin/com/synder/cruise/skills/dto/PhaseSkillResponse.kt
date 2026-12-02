package com.synder.cruise.skills.dto

import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus

/** A skill a phase of the project gets: offered or required ([mode]), and what it is now ([status], [needsTests], [hasScripts]). */
data class PhaseSkillResponse(
    val skillId: String,
    val name: String,
    val collection: String,
    val description: String?,
    val mode: SkillMode,
    val status: SkillStatus,
    val needsTests: Boolean,
    val hasScripts: Boolean,
)
