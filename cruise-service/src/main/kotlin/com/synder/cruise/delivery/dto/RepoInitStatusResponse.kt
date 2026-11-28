package com.synder.cruise.delivery.dto

data class RepoInitStatusResponse(
    val basePath: String,
    val inProgress: Boolean,
    val repos: List<RepoStatus>,
    val refreshInProgress: Boolean = false,
)
