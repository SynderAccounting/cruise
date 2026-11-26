package com.synder.cruise.delivery.github.webhook.service

import java.time.Instant

/** The webhook as a project's settings show it; [connected] means the organization connected an installation. */
data class WebhookStatus(
    val configured: Boolean,
    val connected: Boolean,
    val lastEvent: WebhookEvent?,
    val lastReceivedAt: Instant?,
)
