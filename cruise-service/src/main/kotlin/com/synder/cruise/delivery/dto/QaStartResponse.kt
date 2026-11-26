package com.synder.cruise.delivery.dto

data class QaStartResponse(
    val started: Boolean,
    /** Where to test, once it is knowable — the QA application picks a test server asynchronously. */
    val environment: String?,
    val message: String,
    val warnings: List<String> = emptyList(),
)
