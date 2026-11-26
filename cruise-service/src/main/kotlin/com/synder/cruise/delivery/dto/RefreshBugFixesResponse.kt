package com.synder.cruise.delivery.dto

/** What Refresh in the Bugs tab read: the task's bug fixes as they are now, and what could not be read from GitHub. */
data class RefreshBugFixesResponse(
    val bugFixes: List<BugFixResponse>,
    val problems: List<String>,
)
