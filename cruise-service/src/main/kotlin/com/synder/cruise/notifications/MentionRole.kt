package com.synder.cruise.notifications

/** Whom a message mentions — resolved by each channel to its own kind of person (an account id, a Slack user, a login). */
enum class MentionRole(
    val label: String,
) {
    /** The person a question is for: Research's — the issue's assignee, else its reporter; a QA agent's — the mentor or the PO it names. */
    ASKED("The person asked"),
    OWNER("Task owner"),
    ASSIGNEE("Assignee"),
    REPORTER("Reporter"),
    APPROVER("Who approved"),
    REVIEWERS("Pull request reviewers"),
    ;

    companion object {
        fun byName(name: String): MentionRole? = entries.firstOrNull { it.name == name }
    }
}
