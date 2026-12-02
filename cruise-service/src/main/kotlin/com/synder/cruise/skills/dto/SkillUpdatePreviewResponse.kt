package com.synder.cruise.skills.dto

/**
 * What an update of a collection would bring, read as the update reads its source, before anything changes: the [commit]
 * read — which the update then asks for; null for an archive — the [skills] found, each kept one with the marks its row has;
 * the names of the skills it would add, remove and keep; the phases of the organization's projects that would lose a
 * removed skill ([losing]); the room the files would take ([sizeBytes]) and why they would not fit the organization's room
 * for skills ([roomProblem], null when they would).
 */
data class SkillUpdatePreviewResponse(
    val commit: String?,
    val skills: List<FoundSkillResponse>,
    val added: List<String>,
    val removed: List<String>,
    val kept: List<String>,
    val losing: List<LosingPhaseResponse>,
    val sizeBytes: Long,
    val roomProblem: String?,
)
