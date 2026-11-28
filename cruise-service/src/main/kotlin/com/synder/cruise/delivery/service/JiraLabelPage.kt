package com.synder.cruise.delivery.service

/** One page of the label picker: what to show, how many matched in all, and whether to keep scrolling. */
data class JiraLabelPage(
    val items: List<String>,
    val total: Int,
    val hasMore: Boolean,
    /** True when Jira could not be read — an empty page then means "unknown", not "no labels". */
    val failed: Boolean = false,
)
