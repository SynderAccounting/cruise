package com.synder.cruise.delivery.dto

/** An available AI engine, for the per-phase model selector UI. */
data class EngineInfo(
    val id: String,
    val displayName: String,
    /** The model names offered for it — the platform's setting of them (`EngineModels`); any other name may be typed. */
    val models: List<String>,
    val supportedAuth: List<String>,
    /** How a project that names no method for it signs it in (`AgentEngine.defaultAuth`): Claude by subscription, the others by API key. */
    val defaultAuth: String,
    /**
     * Whether the open organization may run it by subscription: always for Claude; for Codex and Gemini — a login kept on
     * this server — only where the platform allows it (`EngineSubscriptionPolicy`).
     */
    val subscriptionAllowed: Boolean = true,
)
