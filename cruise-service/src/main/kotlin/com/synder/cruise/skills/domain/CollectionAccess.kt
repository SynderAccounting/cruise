package com.synder.cruise.skills.domain

import java.util.UUID

/** Which projects of its organization may use a collection of skills: all of them, or [projectIds] only. */
data class CollectionAccess(
    val allProjects: Boolean,
    val projectIds: Set<UUID> = emptySet(),
) {
    companion object {
        /** For every project of the organization: what a collection is for unless its managers choose otherwise. */
        val ALL_PROJECTS = CollectionAccess(allProjects = true)
    }
}
