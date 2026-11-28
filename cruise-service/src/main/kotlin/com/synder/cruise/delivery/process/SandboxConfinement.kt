package com.synder.cruise.delivery.process

/** What a sandboxed run's command is built from, besides what each start adds ([AgentRun.command]). */
class SandboxConfinement(
    /** The bwrap that runs it. */
    val bwrap: String,
    /** The layout of every run of the project; [AgentRun.command] fills in the start's own directories. */
    val layout: SandboxLayout,
)
