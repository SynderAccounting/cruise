package com.synder.cruise.delivery.dto

/** One custom-field id this codebase reads, resolved against a real issue. */
data class JiraFieldRefDto(
    val purpose: String,
    val fieldId: String,
    /** The field's label on that issue, or null when the issue has no such field at all. */
    val nameInProject: String?,
    /** Whether the issue actually has something in it — present but empty is a different answer. */
    val hasValue: Boolean = false,
)
