package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.FullReworkDocuments
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.BugFixFeedbackSource
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFixFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.repository.DeliveryBugFixFeedbackRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.failRunning
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Destructive "start over" for a task phase or a QA bug fix: closes PR(s), deletes branches on
 * GitHub and locally, wipes the attempt's DB state, and relaunches from a clean base. Remote
 * (GitHub) steps are best-effort — failures become [FullReworkOutcome.warnings]; the local + DB
 * teardown always completes. The soft alternative (rework-in-place with feedback) stays in
 * [DeliveryService.requestChanges] / [DeliveryQaBugfixService.requestBugFixChanges].
 */
@Service
class FullReworkService(
    private val taskRepository: DeliveryTaskRepository,
    private val bugFixRepository: DeliveryBugFixRepository,
    private val bugFixPrRepository: DeliveryBugFixPrRepository,
    private val bugFixFeedbackRepository: DeliveryBugFixFeedbackRepository,
    private val agentSessionManager: AgentSessionManager,
    private val workspaceManager: SessionWorkspaceManager,
    private val gitExecutor: GitExecutor,
    private val deliveryService: DeliveryService,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val repoTargetTeardownService: RepoTargetTeardownService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val documentStore: PhaseDocumentStore,
    private val storageTargets: DocumentStorageTargets,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val documentReader: PhaseDocumentReader,
    private val gitHubClient: GitHubClient,
    private val taskLog: TaskLog,
    private val phaseStarts: PhaseStarts,
    private val taskWriter: DeliveryTaskWriter,
    private val handovers: JiraHandoverRepository,
    private val bugFixWriter: DeliveryBugFixWriter,
    private val sourceCollectorService: SourceCollectorService,
    /** The flags that stop a task for a person, settled by a Full rework. Null only in tests that build this by hand. */
    private val needsHumanFlagsService: NeedsHumanFlagsService? = null,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    fun fullReworkTask(
        id: UUID,
        fromPhase: DeliveryPhase,
        comment: String?,
        repos: List<String>? = null,
    ): FullReworkOutcome = readableErrors("Full rework of the task") { doFullReworkTask(id, fromPhase, comment, repos) }

    private fun doFullReworkTask(
        id: UUID,
        fromPhase: DeliveryPhase,
        comment: String?,
        repos: List<String>?,
    ): FullReworkOutcome {
        val asked = taskRepository.findById(id).orElseThrow { IllegalArgumentException("No task $id") }
        // Refused before anything is cancelled or torn down; checked again on the task as it is once the teardown begins.
        requireRestartable(asked, fromPhase)
        // A person reworking the task has decided how it goes on: whatever stopped it for them is settled.
        needsHumanFlagsService?.clearByCruise(asked, "a person asked for a full rework")
        // So is a rework with no GitHub organization to close the old pull requests in — read once, here, and carried
        // into the teardown: a second read after the session is killed and the external runs are abandoned would leave
        // both undone with nothing relaunched, were the organization cleared in between.
        val org = GitHubOrgName.require(deliverySettingsResolver)
        // No start may begin while the rework tears the task down — one accepted now would prepare the very worktrees
        // removed below. The relaunch after it is a start of its own, made once the task is open again.
        val torn =
            phaseStarts.closing(id) {
                // The rework tears down the very worktree a start being prepared works in — and one cancelled before may
                // still be winding down in it: the start is cancelled, and every such worker given up to 30 s to leave its
                // git work. One still there refuses the rework before anything is torn down. The task is read again
                // afterwards — what the worker wrote while it stopped is part of it.
                phaseStarts.cancelAndWait(id, "full rework from $fromPhase")
                val task = taskRepository.findById(id).orElseThrow { IllegalArgumentException("No task $id") }
                // One person's doing from end to end: closing the old PRs, the docs-restore commit and the relaunch.
                task to taskGitHubIdentityService.onBehalfOfOwner(task) { tearDown(task, fromPhase, repos, org) }
            }
        val (task, warnings) = torn
        // From the first phase the task is read again from scratch: its next snapshot is asked for before the relaunch, so the
        // relaunched phase start finds it queued rather than asking for another. Never a reason for the rework to fail.
        if (fromPhase == task.phasesList().firstOrNull()) {
            val by = SecurityContextHolder.getContext().authentication?.name ?: "full rework"
            runCatching { sourceCollectorService.request(task, SnapshotTrigger.FULL_REWORK, by) }
                .onFailure { logger.warn { "full-rework: ${task.issueKey}'s next snapshot could not be asked for: ${it.message}" } }
        }
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            runCatching {
                deliveryService.relaunchAfterFullRework(id, comment?.takeIf { it.isNotBlank() })
            }.onFailure {
                warnings += "Relaunch failed: ${it.message} — the task is reset to PENDING, use Start"
                logger.warn { "full-rework: relaunch failed for ${task.issueKey}: ${it.message}" }
            }
        }
        logger.info { "full-rework: ${task.issueKey} reset to $fromPhase (${warnings.size} warning(s))" }
        return FullReworkOutcome(warnings)
    }

    /**
     * Everything destructive about a rework of [task] from [fromPhase]: the pull requests and branches of its scope, its
     * state in the database, and the documents restored onto fresh branches. Answers the warnings the remote steps left.
     */
    private fun tearDown(
        task: DeliveryTask,
        fromPhase: DeliveryPhase,
        repos: List<String>?,
        org: String,
    ): MutableList<String> {
        val id = task.id!!
        requireRestartable(task, fromPhase)
        // Resolved before anything destructive happens: an unknown repository is a 400, not a half teardown.
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        task.reworkRepos = resolveReworkScope(task, repos, primaryRepo)
        AuditNote.set(reworkAuditSummary("full rework from $fromPhase", task, task.reworkRepos))
        // Available in ANY phase/status ("start over at any moment"): a live session is killed
        // first, watchdog-style — no terminal callbacks, so nothing races the teardown.
        if (agentSessionManager.isSessionActive(id)) {
            agentSessionManager.abortSession(id)
        }
        // Whatever this rework relaunches, nothing an external agent is still doing on this task may land afterwards —
        // including when the phase it restarts runs here.
        externalAgentDispatchService.abandonActive(id, "full rework from $fromPhase")
        // Who starts the attempt over: an agent that owns it keeps it — its branch and its pull request stay, and the
        // next IMPLEMENT hands it a FULL_REWORK — unless IMPLEMENT itself restarts now, and runs here.
        val fromPhaseExternal = phaseExecutorPolicyService.resolve(task, fromPhase).external
        val agentManaged =
            externalAgentDispatchService.lastImplementWasExternal(id) &&
                (fromPhase != DeliveryPhase.IMPLEMENT || fromPhaseExternal)
        val warnings = mutableListOf<String>()
        val baseBranch = BaseBranch.require(deliverySettingsResolver)
        val keptDocs = PHASE_DOCS.filterKeys { it < fromPhase && it in task.phasesList() }
        // Everything destructive is per-repository, so it all runs over the scope. An out-of-scope repo keeps
        // its PR, its branch, its docs and its counters — that mixed state is the point of the feature.
        val scoped = task.scopedTargets(primaryRepo)

        // 1) Harvest the docs of phases BEFORE fromPhase, per repo target — from wherever they are: the store, the working
        //    copy a local session left them in, or the branch an agent's work lives on.
        val harvested: Map<String, Map<String, String>> =
            scoped.associate { target -> target.repo to documentReader.read(task.issueKey, target.repo, target.branch, keptDocs.values) }

        // 2) Remote + local teardown per target (remote failures → warnings, never abort).
        // Monitors go quiet on EVERY target, in scope or not: PrReviewMonitorService.checkActiveReviews picks
        // tasks by "has an active monitor with a PR" regardless of phase, so an out-of-scope repo's live
        // monitor could start a review session in the middle of this teardown.
        // DeliveryLifecycleService.activateReviewMonitorsIfPossible turns them back on when the task reaches
        // REVIEW again, so an untouched, already-approved PR still counts towards allTargetsApproved.
        taskWriter.update(id) { fresh ->
            fresh.reworkRepos = task.reworkRepos
            fresh.repoTargets.forEach { it.reviewMonitorActive = false }
        } ?: throw IllegalArgumentException("No task $id")
        for (target in scoped) {
            // Nothing on GitHub = nothing to delete; skip the pointless 422. Asked of GitHub too: the prep push of older
            // external runs never set branchCreated.
            val onGitHub = target.branchCreated || branchOnGitHub(org, target)
            if (agentManaged && (onGitHub || target.prUrl != null)) {
                // The portal's own copy of the branch goes; the branch and the pull request are the agent's to start over.
                warnings += repoTargetTeardownService.teardown(target.repo, target.branch, prUrl = null, deleteRemoteBranch = false)
                target.attemptDiscarded = true
            } else {
                warnings += repoTargetTeardownService.teardown(target.repo, target.branch, target.prUrl, onGitHub)
            }
        }

        // 3) DB reset — always completes.
        // The store keeps what the branches no longer will: earlier phases' documents survive the restart, the re-run
        // phases' documents are thrown away with the attempt they belonged to. The portal's own copy included, which is
        // where an external phase finds the kept ones.
        scoped.forEach { FullReworkDocuments.wipeFrom(documentStore, task.issueKey, it.repo, fromPhase) }
        if (fromPhaseExternal) {
            harvested.forEach { (repo, docs) ->
                docs.forEach { (name, content) -> runCatching { documentStore.saveOwnCopy(task.issueKey, repo, name, content) } }
            }
        }
        // Onto the task as it is now: the teardown above took seconds on GitHub, and a copy saved after it would undo
        // whatever landed meanwhile.
        val author = SecurityContextHolder.getContext().authentication?.name ?: "unknown"
        val discarded = scoped.filter { it.attemptDiscarded }.map { it.repo }.toSet()
        taskWriter.update(id) { fresh -> startOver(fresh, fromPhase, task.reworkRepos, scoped.map { it.repo }.toSet(), discarded, author) }
            ?: throw IllegalArgumentException("No task $id")

        // 4) Restore docs onto fresh branches + relaunch: prepare() cuts the fresh branch in a worktree.
        //    Only for a phase that runs here: an external one is handed its documents in the work order, and has no
        //    working copy on this box to restore into.
        for (target in scoped.takeIf { !fromPhaseExternal }.orEmpty()) {
            val docs = harvested[target.repo].orEmpty()
            runCatching {
                val workDir =
                    File(
                        reposBasePath,
                        // fresh: never reuse a surviving worktree or cut from origin/{branch} —
                        // a failed GitHub branch delete plus prepare()'s own fetch would
                        // otherwise resurrect the attempt this rework just discarded.
                        workspaceManager.prepare(target.repo, target.branch, WorkspaceSpec.Branch(target.branch, baseBranch, fresh = true)),
                    )
                // The fresh branch can still CARRY the wiped phases' docs — a merged previous
                // attempt put them on base. docs/{key} is made to match the harvested set exactly,
                // so the re-run starts from a blank page instead of the discarded attempt's docs.
                val docsDir = File(workDir, "docs/${task.issueKey}")
                // A working copy's directory: listed, deleted from and written to with no link followed (AgentFiles).
                AgentFiles.list(docsDir, workDir).filterNot { it.name in docs.keys }.forEach { AgentFiles.deleteTree(it, workDir) }
                docs.forEach { (name, content) -> AgentFiles.writeText(File(docsDir, name), workDir, content) }
                // Without the branch as a target, nothing about documents belongs on it: they were never
                // committed, so there is nothing to restore into it either.
                if (docsDir.exists() && storageTargets.git()) {
                    // An exclusion left from when the branch was not a target would make this `git add` refuse the docs.
                    workspaceManager.excludeDocuments(target.repo, task.issueKey, excluded = false)
                    val add = gitExecutor.run(workDir, listOf("add", "-A", "--", "docs/${task.issueKey}/"))
                    if (!add.ok) throw IllegalStateException("git add failed: ${add.output.take(200)}")
                    // -c user.*, not --author: one identity for author and committer — a split renders on
                    // GitHub as "X authored and Y committed".
                    val commit =
                        gitExecutor.run(
                            workDir,
                            TaskGitHubIdentityService.gitIdentityFlags().toList() +
                                listOf("commit", "-m", "${task.issueKey}: restore phase docs for full rework"),
                        )
                    if (!commit.ok && !commit.output.contains("nothing to commit")) {
                        throw IllegalStateException("git commit failed: ${commit.output.take(200)}")
                    }
                }
            }.onFailure { warnings += "Could not restore docs in ${target.repo}: ${it.message}" }
        }
        return warnings
    }

    /**
     * The database half of a rework, on [task] as it is now: [scopedRepos] lose their attempt — all but its pull request
     * and branch where the agent that owns them keeps them ([discarded]) — and the task starts over from [fromPhase].
     */
    private fun startOver(
        task: DeliveryTask,
        fromPhase: DeliveryPhase,
        reworkRepos: String?,
        scopedRepos: Set<String>,
        discarded: Set<String>,
        author: String,
    ) {
        val reworked = task.phase
        task.reworkRepos = reworkRepos
        // A QA hand-over under way belongs to the attempt thrown away: its session was killed above, and nothing of it
        // is written now. Ended here, so the card does not say "handing over" on the task started over.
        handovers.failRunning(task.id!!, "the task was started over from $fromPhase by $author")
        for (target in task.repoTargets.filter { it.repo in scopedRepos }) {
            // A discarded attempt keeps its pull request and branch for the agent to start over on; the comment
            // watermark is reset when the agent's start-over lands, against the comments the pull request has then.
            if (target.repo in discarded) {
                target.attemptDiscarded = true
            } else {
                target.prUrl = null
                target.branchCreated = false
                target.reviewCommentsHandled = 0
            }
            // The scrubbed pull request took the review requests with it — and a restarted one asks again on entering Review.
            target.reviewersRequested = null
            target.approvalCount = 0
            target.lastReviewCheck = null
            target.forgetPrStatus()
            target.reviewDocGenerated = false
            target.reviewDocAttempts = 0
            target.reviewDocFromAgent = false
        }
        // Null the wiped phases' timings IN PLACE: bulk-deleting rows referenced by the managed
        // EAGER collection makes Hibernate throw "No row with the given identifier" on flush; the
        // rows are reused by markPhaseStarted when the phase runs again. Timings are task-level and
        // stay nulled for the WHOLE task even for a single-repository restart — the task genuinely
        // re-enters that phase, and pretending otherwise would be the worse lie.
        task.phaseTimings.filter { it.phase >= fromPhase }.forEach {
            it.startedAt = null
            it.completedAt = null
        }
        task.phase = fromPhase
        task.phaseStatus = PhaseStatus.PENDING
        // A cancelled start's marker goes with it: a task reset to PENDING is not being prepared. What it carried goes too:
        // the relaunch below is a start of its own.
        task.startRequestedAt = null
        task.startRequest = null
        task.currentRepoIndex = 0
        task.watchdogRestarts = 0
        task.reconcileResumes = 0
        task.completedAt = null // a restarted task is no longer completed (DONE restarts)
        // A QA hand-over and the agent's questions belong to the attempt being thrown away: the task is agents'
        // again and the next question is round 1. The Jira sync label is NOT re-added — a person restarting a
        // handed-over task from scratch re-labels it if the pipeline should pick it up again.
        if (task.clearQaHandover()) logger.info { "full-rework: ${task.issueKey} forgot its QA hand-over, clarification rounds and agent verdict" }
        taskLog.replace(
            task,
            "--- FULL REWORK from $fromPhase${reworkScopeSuffix(task.reworkRepos)} by $author ---\n",
            LogArchiveReason.FULL_REWORK,
            phase = reworked,
        )
    }

    /**
     * [fromPhase] must be one of the task's own phases up to IMPLEMENT, and not one it has not reached yet: starting over
     * from a phase ahead of the current one would skip the current phase and its approval, which is no rework at all.
     */
    private fun requireRestartable(
        task: DeliveryTask,
        fromPhase: DeliveryPhase,
    ) {
        require(fromPhase in RESTARTABLE_PHASES && fromPhase in task.phasesList()) {
            "fromPhase must be one of the task's enabled phases up to IMPLEMENT (got $fromPhase)"
        }
        require(fromPhase <= task.phase) {
            "${task.issueKey} is in ${task.phase}: a full rework starts it over from ${task.phase} or an earlier phase, not from $fromPhase"
        }
    }

    fun fullReworkBugFix(
        taskId: UUID,
        bugKey: String,
        comment: String?,
    ): FullReworkOutcome = readableErrors("Full rework of the bug fix") { doFullReworkBugFix(taskId, bugKey, comment) }

    private fun doFullReworkBugFix(
        taskId: UUID,
        bugKey: String,
        comment: String?,
    ): FullReworkOutcome {
        val bf =
            bugFixRepository.findByTaskIdAndBugKey(taskId, bugKey)
                ?: throw IllegalArgumentException("No bug fix for $bugKey")
        if (bf.status != BugFixStatus.MONITORING && bf.status != BugFixStatus.MERGED) {
            throw IllegalStateException("Full rework requires MONITORING or MERGED (current: ${bf.status})")
        }
        val warnings = mutableListOf<String>()

        // 1) Silence the monitor and requeue FIRST: with the fix off MONITORING and its open rows
        //    monitor-inactive, a concurrent monitorFixPrs tick can neither start a session on the
        //    branch being torn down nor (after row deletion) flip the fix to a phantom MERGED.
        //    Each onto its row as it is now: a save of [bf] used to carry its pull requests along as they were when it was
        //    loaded — monitored — and put the monitor straight back on the rows this step had just silenced.
        val prs = bugFixPrRepository.findByBugFixId(bf.id!!)
        val openPrs = prs.filter { !it.merged }
        openPrs.forEach { pr ->
            pr.reviewMonitorActive = false
            pr.id?.let { id -> bugFixWriter.updatePr(id) { it.reviewMonitorActive = false } }
        }
        bf.reworkCount =
            bugFixWriter.update(bf.id!!) { fix ->
                fix.reworkCount += 1
                fix.status = BugFixStatus.PENDING
                fix.mergedAt = null
                fix.watchdogRestarts = 0
                fix.reworkCount
            } ?: throw IllegalArgumentException("No bug fix for $bugKey")
        bugFixRepository.appendLog(bf.id!!, "\n--- FULL REWORK ---\n", Instant.now())

        // 2) Teardown every OPEN PR + its branches; merged rows are history.
        val parentTask = taskRepository.findById(bf.taskId).orElse(null)
        val tearDownOpenPrs = {
            for (pr in openPrs) {
                warnings += repoTargetTeardownService.teardown(pr.repo, pr.fixBranch, pr.prUrl, deleteRemoteBranch = true)
                bugFixPrRepository.delete(pr)
            }
        }
        if (parentTask != null) taskGitHubIdentityService.onBehalfOfOwner(parentTask, tearDownOpenPrs) else tearDownOpenPrs()
        runCatching { deliveryQaBugfixService.deleteScratch(bf) }

        // 3) Feedback + drain: the comment feeds the new session's OPERATOR FEEDBACK section.
        if (!comment.isNullOrBlank()) {
            val author = SecurityContextHolder.getContext().authentication?.name
            bugFixFeedbackRepository.save(DeliveryBugFixFeedback(bf.id!!, BugFixFeedbackSource.HUMAN, author, comment))
        }
        deliveryQaBugfixService.processNext()
        logger.info { "full-rework: bug fix $bugKey requeued as attempt r${bf.reworkCount} (${warnings.size} warning(s))" }
        return FullReworkOutcome(warnings)
    }

    /** Whether GitHub has [target]'s branch; an unreadable GitHub answers no, as the old gate did. */
    private fun branchOnGitHub(
        org: String,
        target: DeliveryRepoTarget,
    ): Boolean = runCatching { TaskGitHubIdentityService.asPortal { gitHubClient.branchExists(org, target.repo, target.branch) } }.getOrDefault(false)

    /**
     * Guard/validation messages pass through untouched; anything unexpected (ORM/IO internals) is
     * re-thrown with a human sentence — the audit log records exception messages verbatim.
     */
    private fun readableErrors(
        what: String,
        block: () -> FullReworkOutcome,
    ): FullReworkOutcome =
        try {
            block()
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            logger.error(e) { "full-rework: unexpected failure" }
            throw IllegalStateException("$what failed midway: ${e.message ?: e.javaClass.simpleName}. The state is safe to retry.", e)
        }

    companion object {
        private val RESTARTABLE_PHASES =
            setOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)
        private val PHASE_DOCS =
            mapOf(
                DeliveryPhase.RESEARCH to "research.md",
                DeliveryPhase.DESIGN to "design.md",
                DeliveryPhase.PLAN to "plan.md",
            )
    }
}
