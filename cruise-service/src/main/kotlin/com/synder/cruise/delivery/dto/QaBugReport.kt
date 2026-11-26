package com.synder.cruise.delivery.dto

/** One bug a QA agent found: what goes wrong, how to make it happen, and what was expected instead. */
data class QaBugReport(
    val title: String,
    val description: String? = null,
    val steps: String? = null,
    val expected: String? = null,
    val actual: String? = null,
) {
    /** The bug's text: its description, then its steps and outcomes under their headings. */
    fun text(): String? =
        listOfNotNull(
            description?.trim()?.takeIf { it.isNotEmpty() },
            steps?.trim()?.takeIf { it.isNotEmpty() }?.let { "**Steps to reproduce**\n$it" },
            expected?.trim()?.takeIf { it.isNotEmpty() }?.let { "**Expected**\n$it" },
            actual?.trim()?.takeIf { it.isNotEmpty() }?.let { "**Actual**\n$it" },
        ).joinToString("\n\n").ifEmpty { null }
}
