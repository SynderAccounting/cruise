package com.synder.cruise.delivery.status

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant
import java.util.UUID

/**
 * Where a task stands, as Cruise says it when somebody asks — the task channel's pinned status in Slack today, wherever else
 * people ask tomorrow. Only what Cruise has recorded: a reason it does not know is not made up.
 */
data class TaskStatus(
    val taskId: UUID?,
    val issueKey: String,
    val title: String,
    val phase: DeliveryPhase,
    val state: TaskState,
    /** When the current phase started; null before it has. */
    val since: Instant?,
    val pullRequests: List<PullRequestLine>,
    /** Why Cruise stopped the task for a person: one line per stop still open. */
    val stops: List<String>,
    /** The question the task waits on, in a line; null when none does. */
    val question: String?,
    /** Who the task waits for and what they do, in a line; null when it waits for nobody. */
    val waitingOn: String?,
    /** The phase after this one; null for a task that is done. */
    val next: DeliveryPhase?,
    val cruiseUrl: String?,
    val jiraUrl: String?,
)

/** How a task's phase stands, in the words a status line uses. */
enum class TaskState(
    val words: String,
) {
    WORKING("Cruise is working"),
    WAITING("waiting for people"),
    STOPPED("stopped for a person"),
    QUEUED("queued"),
    FAILED("failed"),
    READY("ready to start"),
    DONE("done"),
}

/** One pull request of the task, as a status line says it. */
data class PullRequestLine(
    val repo: String,
    val number: Int?,
    val url: String,
    val approvals: Int,
    val approvalsNeeded: Int,
    /** Its review round and the rounds it may have; null before Cruise counted any. */
    val round: Int?,
    val rounds: Int?,
    /** GitHub's word for its checks — SUCCESS, FAILURE, PENDING — null when none ran or nobody read them. */
    val ci: String?,
    /** open, merged or closed, as GitHub says; null before it was read. */
    val state: String?,
    val conflicts: Boolean,
)
