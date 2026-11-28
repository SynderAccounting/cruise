package com.synder.cruise.delivery.dto

import java.time.Instant

data class QaClarificationCommentInfo(
    val author: String?,
    val created: Instant?,
    val text: String,
)
