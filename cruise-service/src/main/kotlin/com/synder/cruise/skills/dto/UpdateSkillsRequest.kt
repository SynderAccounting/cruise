package com.synder.cruise.skills.dto

/**
 * Update a collection fetched from its source: [ref], the commit the update's preview read
 * ([SkillUpdatePreviewResponse.commit]). When the source has moved on since, nothing changes, so what is installed is what
 * was looked at.
 */
data class UpdateSkillsRequest(
    val ref: String? = null,
)
