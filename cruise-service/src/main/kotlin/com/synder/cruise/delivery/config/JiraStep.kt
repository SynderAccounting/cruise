package com.synder.cruise.delivery.config

/**
 * A moment of a task's life the portal may answer with a Jira status: the keys of `delivery.jira-status-map`. Which status
 * a moment takes is the project's to say — workflows differ between organizations — so none is assumed here: a step the
 * project named no status for is a step the portal does not take ([DeliverySettingsResolver.jiraStatus]).
 */
enum class JiraStep(
    val key: String,
) {
    /** Work begins: the first phase starts, or a rework sends the task back to work. */
    WORK_START("workStart"),

    /** The task enters Review, its pull requests waiting for reviewers. */
    IMPLEMENT_DONE("implementDone"),

    /**
     * In Review, every review bot asked on the task's pull requests has reviewed them and Cruise has answered them — or the wait
     * for them (`delivery.review-bots-wait-minutes`) is over.
     */
    REVIEW_BOTS_DONE("reviewBotsDone"),

    /** A person — not a review bot, not Cruise, not the pull request's author — reviewed a pull request or commented on its code. */
    REVIEW_ACTIVITY("reviewActivity"),

    /** Review is over and the task is handed on to QA. */
    REVIEW_READY("reviewReady"),

    /** QA started on the task. */
    QA_STARTED("qaStarted"),

    /** The status QA sets to send the task back: what the bug-fix automation and the rework triage watch for. */
    REWORK("rework"),

    /** The task is done. */
    DONE("done"),
}
