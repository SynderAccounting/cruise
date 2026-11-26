package com.synder.cruise.delivery.dto

import java.time.Instant

/**
 * What a project's pages say about its Claude subscription (`GET /api/delivery/config`), for the banner: paused — its
 * credit ran out — or missing, in a project whose sessions run on this server. Missing is worth a banner only in a project
 * with no other engine connected ([anotherEngineConnected]).
 */
data class ClaudeSubscriptionStatus(
    /** No credential its method needs — no subscription, or no API key: the project's Claude sessions cannot start. */
    val missing: Boolean,
    val paused: Boolean,
    val pausedAt: Instant?,
    /** When the pause ends by itself; null while it is not paused, or when only a manager's resume ends it. */
    val resumeAt: Instant?,
    /** Whose monthly credit the sessions draw. */
    val owner: String?,
    /** What the CLI said when the credit ran out, the key was refused or its rate limit held. */
    val reason: String?,
    /** How the project's Claude runs sign in: `SUBSCRIPTION` or `API_KEY`. */
    val method: String = "SUBSCRIPTION",
    /** Why it is paused ([ClaudePauseInfo.kind]); null while it is not. */
    val kind: String? = null,
    /** Whose the credential in use is: `ORG`, `PROJECT` (the project's own) — null when it has none. */
    val source: String? = null,
    /**
     * [missing], and the project has another engine connected — Codex or Gemini: its work has an engine to run on, so the
     * banner says nothing of the Claude credential nobody set. False while Claude's credential is there.
     */
    val anotherEngineConnected: Boolean = false,
)
