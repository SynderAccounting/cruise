package com.synder.cruise.delivery.dto

/** The document the agent wrote — stored by the portal, where the Documents tab reads it. */
data class QaResultDocument(
    val filename: String? = null,
    val content: String,
)
