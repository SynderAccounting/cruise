package com.synder.cruise.delivery.service

/** Result of a one-off agent CLI invocation. */
data class CliResult(
    val ok: Boolean,
    val exitCode: Int,
    val timedOut: Boolean,
    val output: String,
)
