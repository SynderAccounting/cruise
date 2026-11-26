package com.synder.cruise.security.dto

/** A project's People page: the request's project, and every enabled member of its organization with their access. */
data class ProjectPeopleResponse(
    val project: ProjectPeopleProject,
    val people: List<ProjectPersonResponse>,
)
