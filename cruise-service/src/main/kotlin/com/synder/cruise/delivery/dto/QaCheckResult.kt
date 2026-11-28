package com.synder.cruise.delivery.dto

/** One thing the agent checked; free-form beyond the verdict, and reproduced in the document. */
data class QaCheckResult(
    val name: String,
    val status: String,
    val details: String? = null,
)
