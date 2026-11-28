package com.synder.cruise.delivery.dto

/** The caller's projects an old link may mean: none, one, or — the same Jira key in two projects — several, oldest first. */
data class ProjectMatchesResponse(
    val matches: List<ProjectMatch>,
)
