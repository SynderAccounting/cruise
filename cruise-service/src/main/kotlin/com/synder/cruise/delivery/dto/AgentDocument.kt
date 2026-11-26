package com.synder.cruise.delivery.dto

/** One phase document, for one repository — what every agent family hands back instead of committing it. */
data class AgentDocument(
    /** A repository from the work order; omit it for the first one. */
    val repo: String? = null,
    /** Omit it and the phase's own name is used — which is the only name the Documents tab shows. */
    val filename: String? = null,
    val content: String,
)
