package com.synder.cruise.skills.dto

/** The projects a collection is for: all of the organization's ([allProjects], when left out), or [projectIds] only. */
data class CollectionProjectsRequest(
    val allProjects: Boolean? = null,
    val projectIds: List<String?>? = null,
)
