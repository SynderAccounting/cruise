package com.synder.cruise.delivery.dto

/** The guide's content payload for preview/download. */
data class RepoAgentsFileResponse(
    val repo: String,
    val fileName: String,
    val source: String,
    val content: String,
)
