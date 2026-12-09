package com.synder.cruise.delivery.status

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.notifications.phaseTitle

/**
 * Who a task waits for and what they do, from what Cruise has recorded — a line for a status, or null while it waits for
 * nobody (Cruise working, the task done). [person] names whoever leads the task: its Jira assignee, else its owner.
 */
internal object WaitingOn {
    fun of(
        task: DeliveryTask,
        state: TaskState,
        prs: List<PullRequestLine>,
        question: String?,
        person: String?,
    ): String? {
        val who = person ?: "its owner"
        val phase = phaseTitle(task.phase)
        return when (state) {
            TaskState.WORKING, TaskState.DONE -> null
            TaskState.STOPPED -> "$who lets Cruise go on or takes the task over, on its page in Cruise"
            TaskState.QUEUED -> "a free session slot, then $phase starts"
            TaskState.FAILED -> "$who runs $phase again or takes it over"
            TaskState.READY -> if (task.autopilot) "the autopilot, which starts $phase" else "$who starts $phase"
            TaskState.WAITING -> waiting(task, prs, question, who, phase)
        }
    }

    private fun waiting(
        task: DeliveryTask,
        prs: List<PullRequestLine>,
        question: String?,
        who: String,
        phase: String,
    ): String =
        when {
            question != null -> "an answer to the question above"
            task.phase.isQaPhase -> "QA — ${task.qaTester ?: "the people in the QA field"} — in $phase"
            task.phase == DeliveryPhase.REVIEW && prs.any { it.state != "merged" && it.approvals < it.approvalsNeeded } ->
                "reviewers, who approve the pull request in GitHub"
            task.phase == DeliveryPhase.REVIEW -> "$who, who approves Review in Cruise"
            else -> "$who, who reads $phase's document and approves it"
        }
}
