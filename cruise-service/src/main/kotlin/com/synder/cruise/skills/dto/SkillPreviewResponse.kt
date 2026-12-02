package com.synder.cruise.skills.dto

import com.synder.cruise.skills.domain.SkillSourceType

/**
 * What a source holds, read as an install reads it, before anything is installed: the collection's [name] unless one is
 * typed, where it comes from — for a repository, or a plugin's, the commit read ([sourceRef]), which the install then asks
 * for — whether its root has a setup script Cruise does not run, the room its files would take ([sizeBytes]) and why they
 * would not fit the organization's room for skills ([roomProblem], null when they would), its [skills], each as it would be
 * installed, and for a Claude Code plugin what of it is not installed ([leftOut]; null for any other source).
 */
data class SkillPreviewResponse(
    val name: String,
    val sourceType: SkillSourceType,
    val sourceUrl: String?,
    val sourceRef: String?,
    val needsSetup: Boolean,
    val sizeBytes: Long,
    val roomProblem: String?,
    val skills: List<FoundSkillResponse>,
    val leftOut: LeftOutResponse? = null,
)
