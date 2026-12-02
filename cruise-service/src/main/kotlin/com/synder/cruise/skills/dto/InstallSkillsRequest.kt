package com.synder.cruise.skills.dto

/**
 * Install a public GitHub repository's skills: its [url], the collection's [name] — the repository's name when left out —
 * [ref], the commit a preview read ([SkillPreviewResponse.sourceRef]): when the repository has moved on since, nothing is
 * installed, so what is installed is what was looked at; left out, the repository's newest commit is installed. The
 * projects it is for: all of the organization's ([allProjects], when left out), or [projectIds] only. And the [marks] of the
 * skills it holds: a skill not marked gets none.
 */
data class InstallSkillsRequest(
    val url: String? = null,
    val name: String? = null,
    val ref: String? = null,
    val allProjects: Boolean? = null,
    val projectIds: List<String?>? = null,
    val marks: List<SkillMarkRequest?>? = null,
)
