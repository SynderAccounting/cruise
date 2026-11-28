package com.synder.cruise.notifications.dto

data class NotificationEventView(
    val id: String,
    val title: String,
    val description: String,
    val group: String,
    val groupTitle: String,
    /** Every name its texts may use. */
    val fields: List<String>,
    /** TASK or ISSUE: what an issue-addressed channel writes on. */
    val subject: String,
    /** RESEARCH or QA_CLARIFICATION for a question whose answer Cruise reads back; null otherwise. */
    val question: String?,
    /** Whether a message on it may be narrowed to some phases. */
    val byPhase: Boolean,
)
