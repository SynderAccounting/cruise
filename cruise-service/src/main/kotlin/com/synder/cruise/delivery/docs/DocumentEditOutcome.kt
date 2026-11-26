package com.synder.cruise.delivery.docs

/**
 * Where the edit's text now is, in order — written by this save, or found already there (by a retry, or by a second
 * person saving the same text): "GitHub", "working copy", "store". [warnings] are what the person should know of a
 * save that passed: the portal's working copy still holding the old text, which the tab may show until it catches up.
 */
data class DocumentEditOutcome(
    val writtenTo: List<String>,
    val warnings: List<String> = emptyList(),
)
