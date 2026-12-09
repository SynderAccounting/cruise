package com.synder.cruise.delivery.status

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit
import com.synder.cruise.delivery.service.PrUrls
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.jira.JiraClient
import org.springframework.stereotype.Component

/**
 * A task's [TaskStatus], read from what Cruise keeps: its phase, its pull requests as the review monitor last read them, the
 * stops still open, the question it waits on. Run as the task's project.
 */
@Component
class TaskStatusReader(
    private val settings: DeliverySettingsResolver,
    private val needsHumanFlagsService: NeedsHumanFlagsService,
    private val roundLimit: ReviewRoundLimit,
    private val conflicts: ResearchConflictRepository,
    private val links: PortalLinks,
    private val jira: JiraClient,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
) {
    fun of(task: DeliveryTask): TaskStatus {
        val stops = task.id?.let { needsHumanFlagsService.open(it) }.orEmpty()
        val prs = task.repoTargets.filter { it.prUrl != null }.map { prLine(task, it) }
        val state = stateOf(task, stopped = stops.isNotEmpty())
        val question = questionOf(task)
        return TaskStatus(
            taskId = task.id,
            issueKey = task.issueKey,
            title = task.summary.orEmpty(),
            phase = task.phase,
            state = state,
            since =
                task.phaseTimings
                    .filter { it.phase == task.phase }
                    .mapNotNull { it.startedAt }
                    .maxOrNull(),
            pullRequests = prs,
            stops = stops.map { "${it.reason.title}: ${it.detail}" },
            question = question,
            waitingOn = WaitingOn.of(task, state, prs, question, task.assignee ?: taskGitHubIdentityService.ownerOf(task)),
            next = task.phaseAfter().takeIf { task.phase != DeliveryPhase.DONE },
            cruiseUrl = links.taskUrl(links.projectAddress(), task.issueKey),
            jiraUrl = if (task.inJira) runCatching { "${jira.browseBaseUrl()}/${task.issueKey}" }.getOrNull() else null,
        )
    }

    private fun stateOf(
        task: DeliveryTask,
        stopped: Boolean,
    ): TaskState =
        when {
            task.phase == DeliveryPhase.DONE -> TaskState.DONE
            stopped -> TaskState.STOPPED
            task.queued -> TaskState.QUEUED
            task.phaseStatus == PhaseStatus.RUNNING -> TaskState.WORKING
            task.phaseStatus == PhaseStatus.FAILED -> TaskState.FAILED
            task.phaseStatus == PhaseStatus.PENDING -> TaskState.READY
            else -> TaskState.WAITING
        }

    private fun prLine(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): PullRequestLine {
        val number = PrUrls.numberOf(target.prUrl)
        return PullRequestLine(
            repo = target.repo,
            number = number,
            url = target.prUrl!!,
            approvals = target.approvalCount,
            approvalsNeeded = settings.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, DEFAULT_APPROVALS),
            round = target.prReviewRounds,
            rounds =
                if (target.prReviewRounds != null && task.id != null &&
                    number != null
                ) {
                    roundLimit.allowed(task.id!!, target.repo, number)
                } else {
                    null
                },
            ci = target.prCiState?.takeIf { it != "NONE" },
            state = target.prState?.lowercase(),
            conflicts = target.prConflicts == true,
        )
    }

    /** The question the task waits on: its QA agent's open one, or Research's conflicts while Research waits on them. */
    private fun questionOf(task: DeliveryTask): String? {
        val asked = task.openClarification()?.takeIf { task.qaAgentResolution == QaVerdict.NEED_CLARIFICATION }
        if (asked != null) return "The QA agent asks: ${asked.question.trim().take(MAX_QUESTION)}"
        if (task.phase != DeliveryPhase.RESEARCH || task.phaseStatus != PhaseStatus.WAITING_APPROVAL) return null
        val started =
            task.phaseTimings
                .filter { it.phase == DeliveryPhase.RESEARCH }
                .mapNotNull { it.startedAt }
                .maxOrNull()
        val found = task.id?.let { conflicts.findFirstByTaskIdOrderByCreatedAtDesc(it) } ?: return null
        if (started != null && found.createdAt?.isBefore(started) == true) return null
        return "Research found conflicts between the task's sources and waits for an answer"
    }

    private companion object {
        const val DEFAULT_APPROVALS = 2
        const val MAX_QUESTION = 300
    }
}
