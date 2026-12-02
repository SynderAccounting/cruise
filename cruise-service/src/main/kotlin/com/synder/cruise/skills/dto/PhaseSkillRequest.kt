package com.synder.cruise.skills.dto

/** A skill to give a phase: its [skillId], and [mode] — `OFFER` (when left out) or `REQUIRE`. */
data class PhaseSkillRequest(
    val skillId: String? = null,
    val mode: String? = null,
)
