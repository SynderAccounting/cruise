package com.synder.cruise.security.dto

/**
 * An organization with local sessions: an engine its sessions can run on. Done with Claude's credential set ([claude]) — its
 * subscription, or its API key when its projects run Claude by one ([method], `SUBSCRIPTION` or `API_KEY`) — or with
 * another engine connected ([connected] names every one that is, Claude first): a project runs on any of them, so an
 * organization on Gemini alone is not asked for a Claude subscription. [others] are the engines beside Claude it may
 * connect, by name — what the page offers.
 */
data class EngineStep(
    override val missing: List<String>,
    override val counted: Boolean = true,
    val method: String = "SUBSCRIPTION",
    val claude: Boolean,
    val connected: List<String>,
    val others: List<String>,
) : ChecklistStep {
    override val id = "engine"
    override val done: Boolean get() = missing.isEmpty()
}
