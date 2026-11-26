package com.synder.cruise.delivery.dto

/** What the document has to be, and the one guardrail PLAN has to apply. */
data class AnalystRulesPayload(
    /** The file this phase produces under docs/{issueKey} — "research.md", "design.md", "plan.md". */
    val documentName: String,
    /** Its headings, in order: the same shape a local session is asked for (PhaseDocuments). */
    val documentSections: List<String>,
    /** PLAN's decomposition guardrail — over these, the plan proposes sub-tasks instead of one change. */
    val prMaxFilesBackend: Int,
    val prMaxLinesBackend: Int,
    val prMaxFilesFrontend: Int,
    /** Always true: the portal writes and commits the document. Pushing anything is the agent's bug. */
    val portalWritesTheDocument: Boolean = true,
)
