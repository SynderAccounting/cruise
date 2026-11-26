package com.synder.cruise.delivery.dto

data class QaTaskCard(
    val number: Int,
    val status: String?,
    val infraStatus: String?,
    val deployedRepos: Map<String, String>,
    val failedDeployments: List<String>,
    val prTitle: String?,
)
