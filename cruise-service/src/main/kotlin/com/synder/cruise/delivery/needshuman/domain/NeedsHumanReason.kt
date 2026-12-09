package com.synder.cruise.delivery.needshuman.domain

/** Why Cruise stopped a task and waits for a person ([NeedsHumanFlag]), with the words the card and the message say it in. */
enum class NeedsHumanReason(
    val title: String,
) {
    /** A pull request had every review round the project allows. */
    REVIEW_ROUND_LIMIT("Review round limit reached"),

    /** A pull request changes more files than its plan, by more than the project allows. */
    PR_GROWTH("The pull request grew past its plan"),

    /** The agent says its change departs from plan.md. */
    PLAN_CONFLICT("The change departs from the plan"),

    /** The agent says it cannot go on without a person. */
    AGENT_ASKED("The agent asks for a person"),

    /** The QA agent working on the task has not been heard from for longer than the project allows. */
    QA_AGENT_SILENT("The QA agent went silent"),
}
