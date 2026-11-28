package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskBug
import com.synder.cruise.delivery.domain.TaskBugSource
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.QaBugReport
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.repository.TaskBugRepository
import com.synder.cruise.integration.jira.JiraIssue
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The acceptance bugs of tasks made in Cruise: filed by the task's QA agent with its FAILED report,
 * or by a person with Report bug on the card while the task is in a QA phase; fixed by the bug-fix flow as a Jira task's
 * bug sub-issues are. A Jira task's bugs stay in Jira — they are never filed here.
 *
 * To the bug-fix flow a bug here looks as a Jira bug does ([issueOf]): its key, title, text and status. Where the flow
 * comments on a Jira bug, it says nothing for one of these; where it moves a Jira bug's status, it moves this one's
 * ([moveTo]).
 */
@Service
class CruiseBugsService(
    private val bugs: TaskBugRepository,
    private val keys: TaskKeys,
    private val taskLog: TaskLog,
) {
    /** [task]'s bugs, oldest first, as the card and the bug-fix scan list a Jira task's. */
    fun list(task: DeliveryTask): List<TaskBugResponse> =
        bugs.findByTaskIdOrderByCreatedAtAsc(task.id!!).map { TaskBugResponse(it.bugKey, it.summary, it.status, BUG_TYPE, null, it.description) }

    /** Whether [bugKey] names a bug filed here rather than a Jira issue. */
    fun isCruiseBug(bugKey: String): Boolean = bugs.existsByBugKey(bugKey)

    /** Bug [bugKey] as the bug-fix flow reads a Jira bug; null when it is no bug of here. */
    fun issueOf(bugKey: String): JiraIssue? =
        bugs.findByBugKey(bugKey)?.let { bug ->
            JiraIssue(
                key = bug.bugKey,
                summary = bug.summary,
                status = bug.status,
                issueType = BUG_TYPE,
                assignee = null,
                qaUsers = emptyList(),
                score = null,
                flagged = false,
                flagComment = null,
                parentKey = null,
                fixVersions = emptyList(),
                migrationConfigChanges = null,
                subtasks = emptyList(),
                timeSpentSeconds = null,
                aggregateTimeSpentSeconds = null,
                affectedProducts = emptyList(),
                affectedProjects = emptyList(),
                customFields = emptyMap(),
                description = bug.description,
            )
        }

    /** Moves bug [bugKey]'s status to [status]; false when it is no bug of here. */
    fun moveTo(
        bugKey: String,
        status: String,
    ): Boolean {
        val bug = bugs.findByBugKey(bugKey) ?: return false
        bug.status = status
        bugs.save(bug)
        return true
    }

    /**
     * Files a bug on [task] — a task made in Cruise, in a QA phase — from [source], by [reportedBy]: its key is the project's
     * next ([TaskKeys]). The task's log says so.
     */
    fun report(
        task: DeliveryTask,
        title: String,
        description: String?,
        source: TaskBugSource,
        reportedBy: String?,
    ): TaskBug {
        require(!task.inJira) { "${task.issueKey} is a Jira issue: file its bugs in Jira, as its sub-issues" }
        require(task.phase.isQaPhase) { "${task.issueKey} is in ${task.phase}: bugs are filed while it is in QA" }
        val summary = title.trim().take(MAX_SUMMARY)
        require(summary.isNotEmpty()) { "A bug needs a title" }
        val bug =
            bugs.save(
                TaskBug(
                    taskId = task.id!!,
                    bugKey = keys.next(),
                    summary = summary,
                    description = description?.trim()?.takeIf { it.isNotEmpty() },
                    source = source,
                    reportedBy = reportedBy,
                ),
            )
        val by = if (source == TaskBugSource.QA_AGENT) "its QA agent" else (reportedBy ?: "a person")
        taskLog.append(task, "\n--- Bug ${bug.bugKey} filed by $by: ${bug.summary} ---\n")
        logger.info { "Filed Cruise bug ${bug.bugKey} on ${task.issueKey} ($source)" }
        return bug
    }

    /** The bugs a QA agent's FAILED report lists, filed on [task]: what it found, each with its steps and outcomes. */
    fun reportFromAgent(
        task: DeliveryTask,
        reports: List<QaBugReport>,
        agent: String?,
    ): List<TaskBug> = reports.filter { it.title.isNotBlank() }.map { report(task, it.title, it.text(), TaskBugSource.QA_AGENT, agent) }

    companion object {
        const val BUG_TYPE = "Bug"

        /** `task_bugs.summary` is varchar(500). */
        private const val MAX_SUMMARY = 500
    }
}
