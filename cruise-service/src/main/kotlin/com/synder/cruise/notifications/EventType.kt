package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * A moment Cruise announces — what a message is sent on. The catalog is code: each event is raised where its moment happens,
 * with [fields] for the message's text ([TaskFields] come with every one). Which messages go out on it, where, with what text
 * and mentioning whom, is the project's settings ([NotificationSettings]); a message on an event below needs no code.
 */
enum class EventType(
    val id: String,
    val title: String,
    val description: String,
    val group: EventGroup,
    ownFields: List<String>,
    val subject: EventSubject = EventSubject.TASK,
    val question: QuestionKind? = null,
    /** Raised for a phase, so a message may be narrowed to some phases. */
    val byPhase: Boolean = false,
) {
    PHASE_STARTED(
        "phase.started",
        "Phase started",
        "A phase of the task starts",
        EventGroup.PHASES,
        listOf("phase"),
        byPhase = true,
    ),
    PHASE_APPROVED(
        "phase.approved",
        "Phase approved",
        "A phase is approved and the task moves on",
        EventGroup.PHASES,
        listOf("phase", "nextPhase", "approver"),
        byPhase = true,
    ),
    PHASE_WAITING(
        "phase.waiting",
        "Phase waiting for approval",
        "A phase has finished its work and waits for a person to approve it",
        EventGroup.PHASES,
        listOf("phase", "nextPhase"),
        byPhase = true,
    ),
    NEEDS_HUMAN(
        "task.needs-human",
        "Needs a person",
        "Cruise stopped the task and waits for a person to let it go on or to take it over",
        EventGroup.PHASES,
        listOf("reason", "detail"),
        byPhase = true,
    ),
    RESEARCH_CONFLICTS(
        "research.conflicts",
        "Research needs an answer",
        "Research finds conflicts between the task's sources",
        EventGroup.ANALYSIS,
        listOf("count", "conflicts"),
        question = QuestionKind.RESEARCH,
    ),
    PR_OPENED(
        "pr.opened",
        "Pull request opened",
        "Implement opens a pull request in a repository",
        EventGroup.PULL_REQUESTS,
        listOf("repo", "prUrl"),
    ),
    ASSIGNEE_SET(
        "jira.assignee-set",
        "Assignee set from the recommendation",
        "Cruise makes the reviewer the implement agent recommended the assignee of an issue that had none",
        EventGroup.PULL_REQUESTS,
        listOf("assignee", "repo"),
    ),
    PR_MERGED(
        "pr.merged",
        "Pull request merged",
        "A pull request of the task is merged",
        EventGroup.PULL_REQUESTS,
        listOf("repo", "prUrl"),
    ),
    QA_STARTED(
        "qa.started",
        "QA started",
        "Start QA deploys the task to a test server",
        EventGroup.QA,
        listOf("testServer"),
    ),
    QA_VERDICT(
        "qa.verdict",
        "QA agent's verdict",
        "The QA agent reports PASSED or FAILED",
        EventGroup.QA,
        listOf("verdict", "note"),
    ),
    QA_QUESTION(
        "qa.question",
        "QA agent asks",
        "The QA agent needs an answer before it goes on",
        EventGroup.QA,
        listOf("audience", "round", "maxRounds", "question"),
        question = QuestionKind.QA_CLARIFICATION,
    ),
    QA_HANDED_OVER(
        "qa.handed-over",
        "QA agent handed over to people",
        "The QA agent gives the task to people to test",
        EventGroup.QA,
        listOf("reason", "closes"),
    ),
    QA_REWORK_FINISHED(
        "qa.rework-finished",
        "QA rework finished",
        "A QA rework from the card pushed its fixes, or found nothing to change",
        EventGroup.QA,
        listOf("outcome"),
    ),
    BUG_FIX_OPENED(
        "bug.fix-opened",
        "Bug fix opened",
        "A bug's fix pull request opens — written on the bug's own issue",
        EventGroup.BUG_FIXES,
        listOf("bugKey", "prUrls"),
        subject = EventSubject.ISSUE,
    ),
    BUG_FIX_MERGED_WITH_COMMENTS(
        "bug.fix-merged-with-comments",
        "Bug fix merged with open comments",
        "A fix is merged on its approvals though review comments stayed unanswered — written on the bug's own issue",
        EventGroup.BUG_FIXES,
        listOf("bugKey", "count", "repo", "prNumber", "attempts", "approvals"),
        subject = EventSubject.ISSUE,
    ),
    TASK_DONE(
        "task.done",
        "Task done",
        "The last phase is approved",
        EventGroup.DONE,
        listOf("gate", "approver", "outcome"),
    ),
    TASK_CLOSED_BY_HAND(
        "task.closed-by-hand",
        "Closed as done by hand",
        "A Lead closes the task with Close as done",
        EventGroup.DONE,
        listOf("note", "outcome"),
    ),
    TASK_CHANNEL_OPENED(
        "slack.channel-opened",
        "Task channel opened",
        "Cruise opens the task's Slack channel, its status pinned at the top",
        EventGroup.LINKS,
        listOf("channel", "channelUrl"),
    ),
    TASK_PICKED_UP(
        "task.picked-up",
        "Picked up in Cruise",
        "An issue becomes a new task in Cruise — written on that issue",
        EventGroup.LINKS,
        emptyList(),
        subject = EventSubject.ISSUE,
    ),
    TASK_LINKED(
        "task.linked",
        "Already in work in Cruise",
        "An issue that turns out to be a task's work is linked to it — written on that issue",
        EventGroup.LINKS,
        emptyList(),
        subject = EventSubject.ISSUE,
    ),
    TASK_FOLDED(
        "task.folded",
        "Task folded into another",
        "A task turns out to be another's work and is folded into it — written on its issues",
        EventGroup.LINKS,
        listOf("foldedKey"),
        subject = EventSubject.ISSUE,
    ),
    PROMPT_CHANGED(
        "prompt.changed",
        "Task prompt changed",
        "Someone other than the owner changes the prompt the task's next session runs under the owner's token",
        EventGroup.SECURITY,
        listOf("what"),
    ),
    ;

    /** Every name a message's text may use on this event. */
    val fields: List<String> = TaskFields.ALL + ownFields

    companion object {
        fun byId(id: String): EventType? = entries.firstOrNull { it.id == id }
    }
}

/** A phase as a message names it: "Research", "Test result". */
fun phaseTitle(phase: DeliveryPhase): String =
    phase.name
        .lowercase()
        .replace('_', ' ')
        .replaceFirstChar { it.uppercase() }
