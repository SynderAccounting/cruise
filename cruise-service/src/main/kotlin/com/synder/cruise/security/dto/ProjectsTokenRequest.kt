package com.synder.cruise.security.dto

import java.util.UUID

/** One GitHub token saved for each of [projectIds] at once — all of them, or none when one is not the person's to name. */
data class ProjectsTokenRequest(
    val projectIds: List<UUID> = emptyList(),
    val githubToken: String? = null,
)
