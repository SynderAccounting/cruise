package com.synder.cruise.skills.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.SkillStatus

/**
 * A skill a preview found ([SkillPreviewResponse]): the [name] a session would invoke it by, its folder ([path], empty for
 * the source's root), whether it runs scripts, the [status] it would be installed with — FAILED with the reason ([error])
 * when it could not be used — and the organization's managers' marks: whether it needs tests, and the phases suggested
 * for it. A new collection's skills have none yet; an update's keep those of the skills it keeps.
 */
data class FoundSkillResponse(
    val name: String,
    val description: String?,
    val path: String,
    val hasScripts: Boolean,
    val needsTests: Boolean,
    val status: SkillStatus,
    val error: String?,
    val suggestedPhases: List<DeliveryPhase>,
)
