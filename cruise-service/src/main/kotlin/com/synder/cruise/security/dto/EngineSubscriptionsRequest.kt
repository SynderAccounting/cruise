package com.synder.cruise.security.dto

/** Whether an organization's projects may run Codex and Gemini by subscription. */
data class EngineSubscriptionsRequest(
    val enabled: Boolean? = null,
)
