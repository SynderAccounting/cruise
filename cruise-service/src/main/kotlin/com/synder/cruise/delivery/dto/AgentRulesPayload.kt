package com.synder.cruise.delivery.dto

data class AgentRulesPayload(
    /** Never true while [runTests] is false: with no test written, "write it first" has nothing to apply to. */
    val tddRequired: Boolean,
    /**
     * Whether this run may write and run tests. False when the portal leaves them to CI: verify with the build and
     * the linter only, and a red build comes back as a CI round — which always says true, since making CI's failing
     * tests pass is that round's whole job.
     */
    val runTests: Boolean = true,
    val prTitleFormat: String,
    val prMaxFilesBackend: Int,
    val prMaxLinesBackend: Int,
    val prMaxFilesFrontend: Int,
    /** The document this run hands back in its result — "implement.md", or "review.md" on a review round. */
    val documentName: String,
    /**
     * Always true: the portal files the document, and commits it itself when the branch is a storage target.
     * An agent committing it is a bug.
     */
    val portalWritesTheDocument: Boolean = true,
    /** On a QA_HANDOVER work order only: what the answer is held to. Null on every other order. */
    val handover: AgentHandoverRules? = null,
)
