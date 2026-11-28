package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.LinkProvider

/** An issue a message is about rather than the task's own: the bug a fix was for, an issue linked to a task. */
data class IssueRef(
    val provider: LinkProvider,
    /** As its tracker names it: `ACME-1502`, `acme-org/api#12`. */
    val key: String,
)
