package com.synder.cruise.delivery.dto

/**
 * A short summary of a phase document: markdown bullet lines, written on the ask and kept nowhere — and the hash of the text
 * it was written from ([PhaseDocumentResponse.contentHash] of that text), which the tab compares with the one it shows.
 */
data class PhaseDocumentSummaryResponse(
    val summary: String,
    val contentHash: String,
)
