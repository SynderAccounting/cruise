package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.docs.DocumentHash

data class PhaseDocumentResponse(
    val phase: String,
    val fileName: String,
    val content: String,
    val source: String = "local",
    val repo: String,
    /**
     * PLAN documents only: the plan carries a Decomposition section that actually proposes work,
     * i.e. the PR-size guardrail really fired. Always false for other phases.
     */
    val decompositionFlagged: Boolean = false,
    /** The SHA-256 of [content]: an edit sends it back, so a document changed meanwhile is not overwritten. */
    val contentHash: String = DocumentHash.of(content),
)
