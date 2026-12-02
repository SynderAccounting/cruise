package com.synder.cruise.skills.dto

/**
 * An install's mark of one skill it finds, by the skill's [name][skill] in any case: whether it is built around running tests
 * ([needsTests], no when left out) and the phases suggested for it — `RESEARCH`, `DESIGN`, `PLAN`, `IMPLEMENT`, `REVIEW`.
 */
data class SkillMarkRequest(
    val skill: String? = null,
    val needsTests: Boolean? = null,
    val suggestedPhases: List<String?>? = null,
)
