package com.synder.cruise.delivery.github.webhook.service

import java.time.Instant

data class WebhookEvent(
    val event: String,
    val action: String?,
    val repository: String?,
    val receivedAt: Instant,
)
