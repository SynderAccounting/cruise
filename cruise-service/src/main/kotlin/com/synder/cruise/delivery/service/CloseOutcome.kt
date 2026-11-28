package com.synder.cruise.delivery.service

/** What Close as done did, step by step, and what it could not do. */
data class CloseOutcome(
    val done: List<String>,
    val warnings: List<String>,
)
