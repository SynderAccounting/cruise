package com.synder.cruise.delivery.dto

/** Who ran a phase — its latest run: a session on this server, or an external agent. What the card writes under it. */
data class PhaseRunnerInfo(
    /** LOCAL (a session on this server) or EXTERNAL (an agent's own machine). */
    val executor: String,
    /** The agent that took the run; null for a local run, and while nobody has taken it. */
    val agent: String? = null,
    /** The agent the run is reserved for, when one was named; null means whichever agent takes it first. */
    val requiredAgent: String? = null,
    /** RUNNING, COMPLETED, FAILED or ABANDONED; an agent's run is PENDING until it is taken, then CLAIMED. */
    val state: String,
    /** The engine a local run used — `anthropic`, `openai` or `google`; null for an agent's run. */
    val engine: String? = null,
)
