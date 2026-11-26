package com.synder.cruise.delivery.docs

/**
 * A summary, and the hash ([DocumentHash]) of the text it was written from — read when it was asked for, which may be newer
 * than the text the tab showed then: the tab compares the hash with its own to tell.
 */
data class DocumentSummary(
    val summary: String,
    val contentHash: String,
)
