package com.synder.cruise.delivery.dto

/** Values offered by the list filters — taken from all tasks, not just the page on screen. */
data class DeliveryFilterOptionsResponse(
    val jiraStatuses: List<String>,
    val issueTypes: List<String>,
    val repos: List<String>,
    val groups: List<PhaseGroupInfo> = emptyList(),
)
