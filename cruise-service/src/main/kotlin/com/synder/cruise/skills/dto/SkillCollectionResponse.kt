package com.synder.cruise.skills.dto

import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import java.time.Instant

/**
 * A collection on the organization's Skills page: where it came from ([sourceUrl] — a plugin's marketplace for a PLUGIN,
 * with the plugin's name in it, [pluginName]; an archive's file name for an ARCHIVE — and the commit it was read at,
 * [sourceRef]), whether it may need setting up on the server, whether its files
 * are in place ([status]), why its last install or update failed ([error]), who installed it and when, the projects it is
 * for — all of the organization's ([allProjects]) or those listed ([projects]) — the room its files take, its skills, and
 * the newest commit its source would install now as last read ([newestCommit], [checkedAt]): one other than [sourceRef]
 * is an update waiting.
 */
data class SkillCollectionResponse(
    val id: String,
    val name: String,
    val sourceType: SkillSourceType,
    val sourceUrl: String?,
    val sourceRef: String?,
    val needsSetup: Boolean,
    val status: SkillStatus,
    val error: String?,
    val installedBy: String?,
    val installedAt: Instant,
    val updatedAt: Instant?,
    val allProjects: Boolean,
    val projects: List<SkillProjectResponse>,
    val sizeBytes: Long,
    val skills: List<SkillResponse>,
    val newestCommit: String?,
    val checkedAt: Instant?,
    val pluginName: String?,
)
