package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.dto.CloseTaskRequest
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Close as done in the task's ⋯: a person the project lets ([CloseByRole]) ends the task at whatever phase it is in, with a
 * reason. Whatever runs on it is stopped as Stop stops it and the task goes to DONE as a close does
 * ([DeliveryService.closeAsDone]); then, as asked, its open pull requests are closed with their branches — the teardown a Full
 * rework makes, as the task's owner — and its Jira issue goes to the project's done status. Merged pull requests stay as they
 * are. Its QA bug fixes have no Stop of their own: one still pending or running is left, and the answer says so.
 */
@Service
class TaskCloseService(
    private val taskRepository: DeliveryTaskRepository,
    private val deliveryService: DeliveryService,
    private val deliveryLifecycleService: DeliveryLifecycleService,
    private val settings: DeliverySettingsResolver,
    private val gitHubClient: GitHubClient,
    private val repoTargetTeardownService: RepoTargetTeardownService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val bugFixRepository: DeliveryBugFixRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    /** The tasks' Slack channels, archived when a task is closed. Null only in tests that build this by hand. */
    private val taskSlackChannelsService: TaskSlackChannelsService? = null,
) {
    fun close(
        taskId: UUID,
        request: CloseTaskRequest,
    ): CloseOutcome = close(taskId, request, takenOver = false)

    /**
     * Take over: a person takes a task Cruise stopped for them ([com.synder.cruise.delivery.needshuman.service.NeedsHumanDecisionsService])
     * and goes on by hand. It closes as Close does — whatever runs stops and the task goes to Done, by whoever may close it at its
     * phase — but its pull requests, its Jira issue and its GitHub issues stay as they are.
     */
    fun takeOver(
        taskId: UUID,
        reason: String,
    ): CloseOutcome = close(taskId, CloseTaskRequest(reason = reason), takenOver = true)

    private fun close(
        taskId: UUID,
        request: CloseTaskRequest,
        takenOver: Boolean,
    ): CloseOutcome {
        val reason =
            request.reason?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw TaskActionRefusal(
                    HttpStatus.BAD_REQUEST,
                    TaskActionRefusal.REASON_REQUIRED,
                    "Say why the task is closed: the reason goes to its Log and the audit",
                )
        val task = taskRepository.findById(taskId).orElseThrow { NotFoundException("Delivery task not found: $taskId") }
        if (task.phase == DeliveryPhase.DONE) {
            throw TaskActionRefusal.conflict(TaskActionRefusal.ALREADY_DONE, "${task.issueKey} is done already")
        }
        if (!CloseByRole.callerMay(settings, task.phase)) {
            throw TaskActionRefusal.forbidden(TaskActionRefusal.CLOSE_NOT_ALLOWED, notAllowed(task))
        }
        val by = Caller.email() ?: "unknown"
        val phase = phaseName(task.phase)
        val note = if (takenOver) "Taken over at $phase by $by: $reason" else "Closed as done at $phase by $by: $reason"
        AuditNote.set("${task.issueKey}: ${if (takenOver) "taken over" else "closed as done"} at ${task.phase} — $reason")
        val closed =
            deliveryService.closeAsDone(
                taskId,
                "\n--- $note ---\n",
                if (takenOver) "taken over by $by" else "closed as done by $by",
                clearStops = !takenOver,
            )
        val done = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (closed.stopped.isNotEmpty()) done += "Stopped ${closed.stopped.joinToString(", ")}"
        done += "Moved ${task.issueKey} to Done from $phase"
        if (request.closePullRequests) closePullRequests(closed.task, done, warnings)
        if (takenOver) leaveTrackers(closed.task, note, done) else moveJira(closed.task, note, request.moveJira, done, warnings)
        bugFixesLeft(taskId)?.let { warnings += it }
        taskLog.append(taskId, (done + warnings).joinToString("") { "$it\n" })
        logger.info { "${task.issueKey} closed as done at ${task.phase} by $by — ${done.size} step(s), ${warnings.size} warning(s)" }
        return CloseOutcome(done, warnings)
    }

    /** Why the caller may not close [task] now: who may, at its phase, by the project's setting. */
    private fun notAllowed(task: DeliveryTask): String {
        val phase = phaseName(task.phase)
        val roles = CloseByRole.rolesFor(settings, task.phase).map { ROLE_NAMES[it] ?: it }
        val who =
            if (roles.isEmpty()) {
                "only the organization's manager may"
            } else {
                "the organization's manager and, in this project, ${roles.joinToString(", ")} may"
            }
        return "You may not close ${task.issueKey} at $phase: $who. Who may close a task at which phase is set in Project settings → Tasks"
    }

    /**
     * Closes [task]'s pull requests that are still open and deletes their branches, as the task's owner — Full rework's teardown.
     * GitHub is asked first: one merged since the last check stays as it is.
     */
    private fun closePullRequests(
        task: DeliveryTask,
        done: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        val open = task.repoTargets.filter { it.prUrl != null && it.prState != PrState.MERGED.name && it.prState != PrState.CLOSED.name }
        if (open.isEmpty()) return
        val org = GitHubOrgName.of(settings)
        if (org == null) {
            warnings += "Pull requests left open: ${GitHubOrgName.NOT_SET}"
            return
        }
        val closed = mutableListOf<String>()
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            for (target in open) {
                val pr = PullRequestMergeRules.label(target)
                if (mergedOnGitHub(org, target)) {
                    done += "Left $pr as it is: it is merged"
                    continue
                }
                val left = repoTargetTeardownService.teardown(target.repo, target.branch, target.prUrl, deleteRemoteBranch = target.branchCreated)
                warnings += left
                if (left.none { it.startsWith("Could not close") }) {
                    closed += target.repo
                    done += if (left.isEmpty()) "Closed $pr and deleted its branch ${target.branch}" else "Closed $pr"
                }
            }
        }
        if (closed.isNotEmpty()) {
            taskWriter.update(task.id!!) { fresh ->
                fresh.repoTargets.filter { it.repo in closed }.forEach { it.prState = PrState.CLOSED.name }
            }
        }
    }

    /** Whether GitHub says [target]'s pull request is merged; a read that fails says no — the close then answers for itself. */
    private fun mergedOnGitHub(
        org: String,
        target: DeliveryRepoTarget,
    ): Boolean {
        val number = PrUrls.numberOf(target.prUrl) ?: return false
        return runCatching { TaskGitHubIdentityService.asPortal { gitHubClient.getPr(org, target.repo, number) } }
            .onFailure { logger.warn { "Could not read ${target.repo} PR #$number before closing it: ${it.message}" } }
            .getOrNull()
            ?.merged == true
    }

    /** A task taken over: its people are told, its Slack channel is archived, its Jira and GitHub issues stay as they are. */
    private fun leaveTrackers(
        task: DeliveryTask,
        note: String,
        done: MutableList<String>,
    ) {
        runCatching { deliveryLifecycleService.onTakenOver(task, note) }
            .onFailure { logger.warn { "Telling of ${task.issueKey} taken over failed: ${it.message}" } }
        taskSlackChannelsService?.archive(task)
        done += "Left the pull requests and the task's issues as they are: the task goes on by hand"
    }

    /** The done announcement ([DeliveryLifecycleService.onClosedAsDone]); what Jira was told is written onto the task as it is now. */
    private fun moveJira(
        task: DeliveryTask,
        note: String,
        moveJira: Boolean,
        done: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        val owned = JIRA_MOVE.capture(task)
        val notMoved =
            try {
                deliveryLifecycleService.onClosedAsDone(task, note, moveJira)
            } catch (e: Exception) {
                logger.warn { "Jira on closing ${task.issueKey} failed: ${e.message}" }
                e.message ?: e.javaClass.simpleName
            }
        if (owned.anyChangeIn(task)) taskWriter.update(task.id!!) { fresh -> owned.applyChanges(task, fresh) }
        // After the closing message: a done task's Slack channel is archived.
        taskSlackChannelsService?.archive(task)
        if (!task.inJira) return
        when {
            !moveJira -> done += "Left the Jira issue where it is, as asked"
            notMoved != null -> warnings += "Jira was not moved: $notMoved"
            else -> done += "Moved the Jira issue to ${task.jiraStatus}"
        }
    }

    /** What is said of the task's QA bug fixes still pending or running: closing does not stop them, as they have no Stop of their own. */
    private fun bugFixesLeft(taskId: UUID): String? {
        val left = bugFixRepository.findByTaskId(taskId).filter { it.status == BugFixStatus.PENDING || it.status == BugFixStatus.RUNNING }
        if (left.isEmpty()) return null
        return "Bug fixes left as they are — a bug fix has no Stop of its own: ${left.joinToString(
            ", ",
        ) { "${it.bugKey} (${it.status.name.lowercase()})" }}"
    }

    companion object {
        /** The roles as a refusal names them. */
        private val ROLE_NAMES =
            mapOf(
                Roles.DEVELOPER to "Developer",
                Roles.QA to "QA",
                Roles.LEAD to "Lead",
                Roles.PROJECT_MANAGER to "Project Manager",
                Roles.PRODUCT_OWNER to "Product Owner",
            )
    }
}
