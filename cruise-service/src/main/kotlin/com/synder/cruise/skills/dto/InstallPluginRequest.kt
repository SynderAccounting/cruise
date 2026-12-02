package com.synder.cruise.skills.dto

/**
 * Install a Claude Code plugin's skills: the marketplace's [url], the [plugin]'s name in it, the collection's [name] — the
 * plugin's when left out — and [ref], the commit of the repository holding the plugin's files that the preview read
 * ([SkillPreviewResponse.sourceRef]): when the plugin has moved on since, nothing is installed. The projects it is for — all
 * of the organization's ([allProjects], when left out), or [projectIds] only — and the [marks] of its skills.
 */
data class InstallPluginRequest(
    val url: String? = null,
    val plugin: String? = null,
    val name: String? = null,
    val ref: String? = null,
    val allProjects: Boolean? = null,
    val projectIds: List<String?>? = null,
    val marks: List<SkillMarkRequest?>? = null,
)
