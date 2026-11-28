package com.synder.cruise.delivery.dto

/**
 * Where the edit's text now is ("GitHub", "working copy", "store"), and what the person should know of it — the tab
 * reads the document again itself, so the answer carries no copy of it.
 */
data class PhaseDocumentEditResponse(
    val writtenTo: List<String>,
    val warnings: List<String>,
)
