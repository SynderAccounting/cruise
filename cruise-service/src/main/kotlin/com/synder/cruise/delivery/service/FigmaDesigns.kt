package com.synder.cruise.delivery.service

/**
 * What the portal found behind the Figma links in a ticket: the frames as pictures, and the frames as
 * facts. Empty when the ticket links no design, when no token is configured, or when Figma refused —
 * and [note] says which, because an agent told "there is no design" when the truth is "the portal could
 * not fetch it" writes a confidently wrong document.
 */
data class FigmaDesigns(
    /** Absolute paths of the rendered PNGs, alongside the ticket's own attachments. */
    val imagePaths: List<String> = emptyList(),
    /** One block per frame: the outline a developer implements from. */
    val text: String? = null,
    val note: String,
)
