package com.synder.cruise.integration.github

data class GitHubPr(
    val number: Int,
    val title: String,
    val state: String,
    val headRef: String,
    val baseRef: String,
    val user: String,
    val assignees: List<String>,
    val mergeable: Boolean? = null,
    val mergeableState: String? = null,
    val merged: Boolean = false,
    val mergedAt: String? = null,
)
