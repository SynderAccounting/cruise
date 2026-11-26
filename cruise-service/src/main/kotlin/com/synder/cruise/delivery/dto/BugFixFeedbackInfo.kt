package com.synder.cruise.delivery.dto

import java.time.Instant

data class BugFixFeedbackInfo(
    val source: String,
    val author: String?,
    val comment: String,
    val createdAt: Instant?,
)
