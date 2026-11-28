package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.process.ProjectHome
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Startup hygiene for session worktrees. Runs BEFORE the startup reconcilers (see the @Order
 * chain in TenantStartup: janitor(1) → task reconciler(10) → bug-fix reconciler(20)) so no session is live:
 * (1) parks every main clone on the base branch and scrubs junk (stash fallout, .claude scripts) — safe because
 * sessions commit their work to branches;
 * (2) `git worktree prune`s stale registrations; (3) removes worktree groups whose branch belongs
 * to no live task and no open fix PR (DONE/deleted tasks, merged fixes); (4) drops the `docs/{KEY}/`
 * exclusion lines of tasks and bug fixes that are over — no session runs yet, and the next one that
 * needs a line writes it again; (5) makes the project's home ([ProjectHome]) and deletes what runs left in the project's
 * directory: every run's temporary directory (`.tmp`) — no run is alive yet — and the QA hand-over, bug-fix and Jira
 * scratch of tasks and fixes that are over.
 */
@Component
class WorkspaceJanitor(
    private val workspaceManager: SessionWorkspaceManager,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskRepository: DeliveryTaskRepository,
    private val bugFixPrRepository: DeliveryBugFixPrRepository,
    private val bugFixRepository: DeliveryBugFixRepository,
    private val gitExecutor: GitExecutor,
    private val projectHome: ProjectHome,
    /** When this portal started, in epoch milliseconds: a run's temporary directory younger than it is a live run's. */
    private val startedAt: () -> Long = { ManagementFactory.getRuntimeMXBean().startTime },
) {
    fun onStartup() {
        try {
            sweep()
        } catch (e: Exception) {
            logger.warn { "workspace janitor failed: ${e.message}" }
        }
    }

    fun sweep() {
        val base = File(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
        val baseBranch = BaseBranch.of(deliverySettingsResolver)

        // A clone is a directory of the project's own, never a link a session left in its place: the git below resets and
        // cleans what it is run in.
        val clones =
            AgentFiles
                .list(base, base)
                .filter { AgentFiles.isDirectory(it) && it.name != SessionWorkspaceManager.WORKTREES_DIR && AgentFiles.isDirectory(File(it, ".git")) }
        val liveTasks = taskRepository.findByPhaseNot(DeliveryPhase.DONE)

        // 1) Park + prune every main clone (skip the .worktrees container itself).
        clones.forEach { clone ->
            parkMainClone(clone, baseBranch)
            gitExecutor.run(clone, listOf("worktree", "prune"))
        }

        // 2) Remove orphaned worktree groups: a branch on no live task target and no open fix PR.
        val liveBranches =
            liveTasks.flatMap { t -> t.repoTargets.map { it.branch } }.toSet() +
                bugFixPrRepository.findByMergedFalseAndClosedFalse().map { it.fixBranch }.toSet()
        val worktrees = File(base, SessionWorkspaceManager.WORKTREES_DIR)
        AgentFiles
            .list(worktrees, base)
            .filter { AgentFiles.isDirectory(it) && it.name !in liveBranches }
            .forEach { group ->
                logger.info { "workspace janitor: removing orphaned group ${group.name}" }
                workspaceManager.releaseGroup(group.name)
            }
        // Never through a link: a `.worktrees` a session turned into one goes as itself.
        if (Files.isSymbolicLink(worktrees.toPath())) AgentFiles.deleteTree(worktrees, base)

        // 3) The exclusion lines of tasks and bug fixes that are over: the main clones' exclude list is the one every
        //    worktree of the clone reads.
        val liveKeys = liveTasks.map { it.issueKey }.toSet() + bugFixRepository.findLiveBugKeys(LIVE_FIX_STATUSES)
        clones.forEach { clone ->
            val dropped = workspaceManager.pruneDocumentExclusions(clone, liveKeys)
            if (dropped > 0) logger.info { "workspace janitor: dropped $dropped finished task or bug exclusion(s) from ${clone.name}" }
        }

        // 4) The project's own directory: its home, made when missing, and the leftovers of runs a restart ended.
        sweepProjectDirectory(base, liveTasks.mapNotNull { it.id?.toString() }.toSet(), liveTasks.map { it.issueKey }.toSet(), liveKeys)
    }

    /**
     * Makes the project's home ([ProjectHome.ensure]) and deletes leftovers under [base]: every run's temporary directory —
     * no run is alive while the janitor works — and the scratch of tasks and fixes that are over: a QA hand-over's
     * (`.qa-handover/{task id}`), a bug fix's screenshots (`.bugfix-scratch/{bug key}-r{n}`) and a phase's Jira attachments
     * (`.jira-scratch/{issue key}`). Scratch of a live task or fix stays: its next run starts from it or makes it afresh. Links
     * are deleted as themselves, never followed.
     */
    private fun sweepProjectDirectory(
        base: File,
        liveTaskIds: Set<String>,
        liveIssueKeys: Set<String>,
        liveKeys: Set<String>,
    ) {
        try {
            projectHome.ensure()
        } catch (e: Exception) {
            logger.warn { "workspace janitor: ${e.message}" }
        }
        // A container that is a link goes as itself; an entry that is one, too. Of the runs' temporary directories, only
        // those older than this portal's start: requests are served before the janitor runs, and a run started since has one.
        val started = startedAt()
        val deleted =
            AgentFiles.clear(File(base, ProjectHome.TMP_DIR), base) { AgentFiles.lastModified(it) < started } +
                AgentFiles.clear(File(base, JiraHandoverService.SCRATCH_DIR), base) { it.name !in liveTaskIds } +
                AgentFiles.clear(File(base, DeliveryQaBugfixService.SCRATCH_ROOT), base) { it.name.replace(ATTEMPT_SUFFIX, "") !in liveKeys } +
                AgentFiles.clear(File(base, JiraPhaseContextReader.ATTACHMENT_ROOT), base) { it.name !in liveIssueKeys && it.name !in liveKeys }
        if (deleted > 0) logger.info { "workspace janitor: deleted $deleted leftover run director(ies) under $base" }
    }

    companion object {
        /**
         * A fix in one of these may still run a session in its worktree — and so may one with a pull request still open,
         * whatever its status ([DeliveryBugFixRepository.findLiveBugKeys]). Any other starts afresh on rework.
         */
        val LIVE_FIX_STATUSES = setOf(BugFixStatus.PENDING, BugFixStatus.RUNNING, BugFixStatus.PR_OPEN, BugFixStatus.MONITORING)

        /** A bug fix's scratch directory is named `{bug key}-r{attempt}` ([DeliveryQaBugfixService.scratchDirFor]). */
        private val ATTEMPT_SUFFIX = Regex("-r\\d+$")
    }

    /**
     * reset --hard + clean -fd FIRST, then checkout base (keeps ignored build caches: no -x).
     * The scrub must precede the checkout: a dirty main clone would otherwise refuse the checkout and stay
     * parked where it is — blocking every `prepare(Branch(...))` on that branch.
     */
    private fun parkMainClone(
        clone: File,
        baseBranch: String?,
    ) {
        gitExecutor.run(clone, listOf("reset", "--hard"))
        // Exclude the generated guide (AGENTS.md, or a CLAUDE.md a clone holds instead): an intentional, uncommitted local
        // file (see SessionWorkspaceManager.seedAgentsFile) that must not be scrubbed like session junk.
        gitExecutor.run(clone, listOf("clean", "-fd", "-e", AgentsFiles.FILE, "-e", AgentsFiles.LEGACY_FILE))
        val head = gitExecutor.run(clone, listOf("rev-parse", "--abbrev-ref", "HEAD"))
        // A project that named no base branch has its clones cleaned where they stand: there is no branch to park them on.
        if (baseBranch != null && head.ok && head.output.trim() != baseBranch) {
            val co = gitExecutor.run(clone, listOf("checkout", baseBranch))
            if (!co.ok) {
                logger.warn { "workspace janitor: cannot park ${clone.name} on $baseBranch: ${co.output.take(200)}" }
            }
        }
    }
}
