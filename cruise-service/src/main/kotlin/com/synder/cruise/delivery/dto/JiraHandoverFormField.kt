package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.config.HandoverField

data class JiraHandoverFormField(
    val field: HandoverField,
    /** "Notes for QA", "Migration config". */
    val label: String,
    /** The Jira field it is written into, e.g. customfield_10000. */
    val jiraField: String,
    /** What the last attempt made, when Jira refused it; else the field's empty shape. */
    val text: String,
    /** Written as [text] whatever is sent: Notes for QA of a task that skips QA. */
    val readOnly: Boolean = false,
)
