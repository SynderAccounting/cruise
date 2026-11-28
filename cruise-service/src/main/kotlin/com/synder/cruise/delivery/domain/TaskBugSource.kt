package com.synder.cruise.delivery.domain

/** Who filed a bug of a task made in Cruise: its QA agent's FAILED report, or a person with Report bug. */
enum class TaskBugSource {
    QA_AGENT,
    PERSON,
}
