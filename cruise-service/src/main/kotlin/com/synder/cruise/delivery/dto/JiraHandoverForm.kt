package com.synder.cruise.delivery.dto

/** What Fill in by hand opens with: a text per field the QA hand-over writes, prefilled. */
data class JiraHandoverForm(
    val fields: List<JiraHandoverFormField>,
    /** The Jira issue the texts are written to: the task's own, or the one linked to it. */
    val issueKey: String,
    /** The task closes after this hand-over, with no QA phase: Notes for QA is fixed, Migration config alone is the person's. */
    val qaSkipped: Boolean = false,
)
