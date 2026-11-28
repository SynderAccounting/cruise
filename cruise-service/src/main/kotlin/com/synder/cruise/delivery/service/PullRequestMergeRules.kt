package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ApprovalGate
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles

/**
 * When a task's pull requests may be merged from Cruise, and by whom: the project's Lead, from Review approved — every pull
 * request meeting the approval rule that releases Review ([ApprovalGate]) — through the QA phases, never once Done. A pull
 * request is ready when it is open, approved by that rule, had no conflicts and no failing build at the last check. The
 * server refuses with these sentences, and the task page shows them on the buttons; GitHub has the final word at merge.
 */
object PullRequestMergeRules {
    /** Whether the caller holds Lead in the request's project — the task's, since a task is read only in its own. */
    fun callerIsLead(): Boolean = Caller.hasRole(Roles.LEAD)

    /** Why [task]'s pull requests may not be merged now, whichever of them; null when they may. */
    fun windowRefusal(
        task: DeliveryTask,
        threshold: Int,
        bots: Set<String>,
    ): String? =
        when {
            task.phase == DeliveryPhase.DONE -> "${task.issueKey} is done — merging from Cruise ends with the task"
            task.phase.isQaPhase -> null
            task.phase == DeliveryPhase.REVIEW && ApprovalGate.approved(task.repoTargets, threshold, bots) -> null
            task.phase == DeliveryPhase.REVIEW ->
                "The review of ${task.issueKey} is not approved yet: every pull request needs ${approvals(threshold)}, at least one from a person"
            else -> "${task.issueKey} is in ${phaseName(task.phase)} — merging opens once its review is approved"
        }

    /** Why [target]'s pull request may not be merged now, as the last check saw it; null when it is ready. */
    fun prRefusal(
        target: DeliveryRepoTarget,
        threshold: Int,
        bots: Set<String>,
    ): String? {
        if (target.prUrl == null) return "${target.repo} has no pull request"
        val pr = label(target)
        return when {
            target.prState == PrState.MERGED.name -> "$pr is merged already"
            target.prState == PrState.CLOSED.name -> "$pr is closed"
            target.prState == null -> "Cruise has not read $pr from GitHub yet — press Refresh first"
            !ApprovalGate.approved(target.approvalCount, target.approvedBy, threshold, bots) ->
                if (target.approvalCount < threshold) {
                    "$pr has ${target.approvalCount} of ${approvals(threshold)}"
                } else {
                    "$pr has no approval from a person yet — bot approvals do not count"
                }
            target.prConflicts == true -> "$pr has conflicts with its base: resolve them first"
            target.prConflicts == null -> "GitHub had not said whether $pr conflicts with its base at the last check — press Refresh"
            target.prCiState == CiState.FAILURE.name -> "The build of $pr is failing: fix it first"
            else -> null
        }
    }

    /**
     * What the task page offers the caller of merging [task]: null unless the project merges from Cruise, the caller is its
     * Lead and the task is between Review approved and Done.
     */
    fun offer(
        task: DeliveryTask,
        settings: DeliverySettingsResolver,
        bots: Set<String>,
    ): MergeOffer? {
        if (task.phase == DeliveryPhase.DONE || !callerIsLead() || !PullRequestMergeSettings.enabled(settings)) return null
        val threshold = settings.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)
        if (windowRefusal(task, threshold, bots) != null) return null
        return MergeOffer(
            method = PullRequestMergeSettings.method(settings),
            deletesBranch = PullRequestMergeSettings.deletesBranch(settings),
            refusals = task.repoTargets.mapNotNull { target -> prRefusal(target, threshold, bots)?.let { target.repo to it } }.toMap(),
        )
    }

    /** "api #1255": the repository and its pull request's number, as the card and the Log name it. */
    fun label(target: DeliveryRepoTarget): String = PrUrls.numberOf(target.prUrl)?.let { "${target.repo} #$it" } ?: target.repo

    /** How the Log and the dialog name [method]. */
    fun methodName(method: MergeMethod): String =
        when (method) {
            MergeMethod.SQUASH -> "squash"
            MergeMethod.MERGE -> "merge commit"
            MergeMethod.REBASE -> "rebase"
        }

    private fun approvals(threshold: Int): String = if (threshold == 1) "1 approval" else "$threshold approvals"
}

/** A phase as a sentence names it: Implement, Test result. */
internal fun phaseName(phase: DeliveryPhase): String =
    phase.name
        .lowercase()
        .replace('_', ' ')
        .replaceFirstChar { it.uppercase() }
