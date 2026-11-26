package com.synder.cruise.delivery.service

/**
 * What one download attempt actually managed to get. The counts exist so that callers can state the truth
 * instead of implying it: "the portal fetched no images" and "the ticket has no images" are different facts,
 * and an agent told the wrong one writes a confidently wrong document.
 */
data class JiraImages(
    /** Absolute paths of the images on disk, ready to be opened. */
    val paths: List<String>,
    /** How many image attachments Jira offered (already filtered by the client to images under 10 MB). */
    val listed: Int,
    /** True when Jira could not even be asked — then [listed] means nothing. */
    val listFailed: Boolean,
) {
    /** One honest line for a prompt or a task log. Never claims more than was actually observed. */
    fun note(): String =
        when {
            listFailed -> "Image attachments: could not be listed (Jira error) — unknown whether the ticket has any."
            listed == 0 -> "Image attachments: none on the ticket (non-images, and images over 10 MB, are never fetched)."
            paths.size == listed -> "Image attachments: $listed fetched and saved to disk."
            else -> "Image attachments: $listed on the ticket, ${paths.size} fetched (${listed - paths.size} could not be downloaded)."
        }
}
