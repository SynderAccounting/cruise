package com.synder.cruise.skills.dto

/**
 * A skill's marks as its organization's managers change them: whether it is built around running tests, and the phases
 * suggested for it — `RESEARCH`, `DESIGN`, `PLAN`, `IMPLEMENT`, `REVIEW`; `[]` for none. Either left out stays as it is.
 */
data class MarkSkillRequest(
    val needsTests: Boolean? = null,
    val suggestedPhases: List<String?>? = null,
)
