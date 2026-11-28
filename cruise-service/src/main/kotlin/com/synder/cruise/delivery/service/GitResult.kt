package com.synder.cruise.delivery.service

data class GitResult(
    val ok: Boolean,
    val exitCode: Int,
    val output: String,
)
