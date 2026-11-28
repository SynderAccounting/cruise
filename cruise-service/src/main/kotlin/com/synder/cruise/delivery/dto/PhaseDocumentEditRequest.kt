package com.synder.cruise.delivery.dto

/** A person's edit of a phase document: the new text, and the hash of the text they opened ([PhaseDocumentResponse.contentHash]). */
data class PhaseDocumentEditRequest(
    val content: String,
    val base: String,
)
