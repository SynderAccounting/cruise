package com.synder.cruise.delivery.domain

import java.time.Instant

/** One human Jira comment captured as (part of) the answer to a QA agent's question. */
data class QaClarificationComment(
    val author: String?,
    val created: Instant?,
    val text: String,
)
