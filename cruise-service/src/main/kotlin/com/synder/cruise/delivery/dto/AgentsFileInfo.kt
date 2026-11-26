package com.synder.cruise.delivery.dto

/**
 * A repository's guide for agents — its root AGENTS.md, or the CLAUDE.md it commits instead — for a repo that is PRESENT
 * on disk.
 */
data class AgentsFileInfo(
    val present: Boolean,
    val generating: Boolean,
    val error: String? = null,
    /** When [present]: "committed" (git-tracked in the repo) or "generated" (untracked, made by the portal). */
    val source: String? = null,
    /** When [present]: the file's name — AGENTS.md, or CLAUDE.md where that is what the clone holds. */
    val fileName: String? = null,
    /** When [present]: when it last changed (ISO-8601) — a generated one's last generation or update, a committed one's last commit. */
    val updatedAt: String? = null,
    /** While [generating]: the engine that is writing it — "Claude", "Codex", "Gemini". */
    val engine: String? = null,
)
