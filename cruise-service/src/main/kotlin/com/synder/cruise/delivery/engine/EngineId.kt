package com.synder.cruise.delivery.engine

/**
 * The agent engines the portal runs, each with the [id] its settings and records keep: a provider of
 * `delivery.models-by-phase`, a key of `delivery.engine-auth`, the engine of a run or a chat, the engine a page is told. The
 * ids are stored, so they stay as they are; code compares engines by these entries, never by the text of an id.
 */
enum class EngineId(
    val id: String,
) {
    CLAUDE("anthropic"),
    CODEX("openai"),
    GEMINI("google"),
    ;

    companion object {
        /** The engine [id] names, as settings and records keep it; null for none, and for an id the portal does not know. */
        fun of(id: String?): EngineId? = entries.firstOrNull { it.id == id }
    }
}
