package com.synder.cruise.delivery.dto

/** Body for PUT /{id}/repos — the repositories to target (rows created in delivery_repo_targets). */
data class UpdateReposRequest(
    val repos: List<String>,
)
