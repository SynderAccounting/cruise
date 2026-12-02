package com.synder.cruise.skills.dto

/** The whole mapping of a project: per phase (`RESEARCH`, `DESIGN`, `PLAN`, `IMPLEMENT`, `REVIEW`) its skills; a phase left out gets none. */
data class ProjectSkillsRequest(
    val phases: Map<String, List<PhaseSkillRequest?>?>? = null,
)
