package com.synder.cruise.delivery.dto

data class RepoInitSummary(
    val total: Int,
    val cloned: Int,
    val failed: Int,
    val skipped: Int,
)
