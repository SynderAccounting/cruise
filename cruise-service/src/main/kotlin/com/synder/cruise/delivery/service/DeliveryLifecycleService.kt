package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryInsight
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryInsightRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubAuthTrouble
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.phaseTitle
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

@Service
class DeliveryLifecycleService(
    private val insightRepository: DeliveryInsightRepository,
    private val jiraClient: JiraClient,
    private val credentialResolver: CredentialResolver,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val workspaceManager: SessionWorkspaceManager,
    private val taskJiraStatusService: TaskJiraStatusService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val gitExecutor: GitExecutor,
    private val phaseDocuments: PhaseDocumentWorkspace,
    private val documentStore: PhaseDocumentStore,
    private val storageTargets: DocumentStorageTargets,
    private val sourceCollectorService: SourceCollectorService,
    /** Closes a done task's GitHub issues. Null only in tests that build this by hand. */
    private val taskNoticesService: TaskNoticesService? = null,
    /** Who is asked to review a pull request as soon as Implement opens it. Null only in tests that build this by hand. */
    private val earlyReviewersService: EarlyReviewersService? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
    /** Where a finished session's log is read from. Null only in tests that build this by hand: they read none. */
    private val taskLog: TaskLog? = null,
) {
    companion object {
        /**
         * The per-target session boundary in a task's log. One owner for it, because it is both something a
         * person reads and the string [scopedSessionLog] slices on: two copies of it would let the writer
         * drift and silently take insight extraction down with it.
         */
        fun sessionStartMarker(
            repo: String,
            phase: DeliveryPhase,
        ): String = "=== SESSION START: $repo ($phase) ==="
    }

    /**
     * Called before an agent session starts for one repo target in a phase. Task-level Jira transitions run only on the
     * first target. SessionWorkspaceManager.prepare fetches the clone; branch creation (local + remote) is deferred until
     * the first push at IMPLEMENT, so CI does not trigger off empty branch-create webhooks during research/design/plan.
     */
    fun onPhaseStart(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        // Task-level Jira transitions — run once per phase start, on the first target only.
        val isFirstTarget = task.currentRepoIndex == 0
        if (!isFirstTarget) return
        // A phase starting is when a task's sources are wanted: the collector queues a snapshot of a task that has none, and
        // notes one Jira changed under since. Its own threads do the work — nothing here waits for it, and it never throws.
        sourceCollectorService.onPhaseStart(task)
        notifierService?.notify(
            NotificationEvent(EventType.PHASE_STARTED, task, mapOf("phase" to phaseTitle(task.phase)), phase = task.phase),
        )
        if (task.phase == task.phasesList().firstOrNull()) {
            taskJiraStatusService.moveTo(task, JiraStep.WORK_START)
            // A task made in Cruise has no issue to label, and a project that named no label has none to add.
            val label = deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_AI_LABEL, "").trim()
            if (label.isNotEmpty() &&
                task.inJira &&
                deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)
            ) {
                try {
                    jiraClient.addLabel(task.issueKey, label)
                } catch (e: Exception) {
                    logger.warn { "Failed to add $label label to ${task.issueKey}: ${e.message}" }
                }
            }
        }
        if (task.phase == DeliveryPhase.REVIEW) activateReviewMonitorsIfPossible(task)
    }

    /**
     * Called after a single target's Claude session ends successfully.
     * Per-target: doc commit/push, PR detection, insight extraction scoped to this session.
     */
    fun onTargetComplete(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        val sessionLog = scopedSessionLog(task, target)
        // What was already on the task before this session's completion ran — so the diagnosis below can tell
        // its own finding apart from a problem the review monitor recorded earlier.
        val troubleAtEntry = task.githubTokenError

        extractInsights(task, target, sessionLog)

        // The phase's product goes to the store before anything else is decided about the phase: every
        // phase writes one, not just IMPLEMENT, and a failure here has to be loud — a phase that reports
        // success having lost its document is worse than one that stops and says so.
        if (phaseDocuments.enabled()) {
            val docsDir = File(workspaceManager.sessionDir(target.repo, target.branch), "docs/${task.issueKey}")
            phaseDocuments.harvest(task.issueKey, target.repo, docsDir)
        }

        when (task.phase) {
            DeliveryPhase.PLAN -> {
                // No push: plan.md stays in the local repo only. The first push to remote
                // happens at IMPLEMENT — it'll bring research/design/plan docs along with it.
                // The Jira "docs URL" comment is also deferred to IMPLEMENT, where the link is reachable.
            }
            DeliveryPhase.IMPLEMENT -> {
                commitAndPushDocs(task, target, "Implement phase complete")
                // Only a pull request of this target's own repository: the session's log mentions others too.
                val prUrl = PrUrls.lastOfRepo(sessionLog, target.repo)
                if (prUrl != null) {
                    val opened = target.prUrl != prUrl
                    // Only on a DIFFERENT pull request: a re-run after Request Changes finds the same one,
                    // and re-requesting review from somebody who already approved resets their approval. An
                    // agent's review summary goes with it — it was written about the pull request being replaced.
                    if (opened) {
                        target.reviewersRequested = null
                        target.reviewDocFromAgent = false
                        target.forgetPrStatus()
                        HandledReviewComments.onPullRequest(target, prUrl)
                    }
                    target.prUrl = prUrl
                    target.reviewMonitorActive = true
                    target.reviewDocGenerated = false
                    target.reviewDocAttempts = 0
                    logger.info { "Activated review monitor for ${task.issueKey} (${target.repo}) — $prUrl" }
                    // Told once per pull request: a re-run that finds the same one has nothing new to say.
                    if (opened) {
                        notifierService?.notify(NotificationEvent(EventType.PR_OPENED, task, mapOf("repo" to target.repo, "prUrl" to prUrl)))
                    }
                }
            }
            else -> {}
        }

        diagnoseGitHubAuth(task, target, sessionLog, troubleAtEntry)
        // After the diagnosis, and not when it found the token broken: the request would fail on the same token and put a
        // second, vaguer message where the diagnosis put the session's own. The monitor's pass asks once it is fixed.
        if (task.phase == DeliveryPhase.IMPLEMENT && task.githubTokenError == troubleAtEntry) {
            try {
                earlyReviewersService?.requestFor(task, target)
            } catch (e: Exception) {
                logger.warn { "Early reviewers failed for ${task.issueKey}/${target.repo}: ${e.message}" }
            }
        }
    }

    /**
     * Did the token stop this session from doing its GitHub work?
     *
     * The agent opens the pull request and pushes the branch itself, under the owner's token, inside its own
     * process — so a token without access does not raise anything the portal could catch. `gh` prints the
     * refusal, the session exits 0, and the phase reports success with nothing on GitHub. Reading the
     * session's own log back is the only place that failure exists.
     *
     * Two bars, on purpose. An unambiguous credential refusal ("Bad credentials", "Permission to ... denied",
     * "Resource not accessible by personal access token") counts wherever it appears. A bare `404`, which is
     * also what reading something that genuinely is not there answers, counts only for an IMPLEMENT target
     * that ended with no pull request — the case where the operation certainly should have worked.
     */
    private fun diagnoseGitHubAuth(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        sessionLog: String,
        troubleAtEntry: String?,
    ) {
        // The docs push in this same call already recorded one — one line on the card, not two.
        if (task.githubTokenError != troubleAtEntry) return
        val evidence =
            GitHubAuthTrouble.inOutput(sessionLog)
                ?: if (task.phase == DeliveryPhase.IMPLEMENT && target.prUrl == null && !implementDocExists(task, target)) {
                    // No pull request AND no implement.md saying why none was needed: this target produced
                    // nothing, so a 404 in its log is the explanation rather than noise.
                    GitHubAuthTrouble.notFoundInOutput(sessionLog)
                } else {
                    null
                }
        if (evidence == null) return
        taskGitHubTroubleService.record(
            task,
            GitHubAuthTrouble.explainOutput(evidence, target.repo, TaskGitHubIdentityService.currentTokenOwner()),
            failPhase = true,
        )
    }

    /** The documented "this repository needed no change" outcome — the same file [implementWorkComplete] accepts. */
    private fun implementDocExists(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): Boolean = implementDocPresent(task.issueKey, target)

    /**
     * A person's approval handed the task over to QA, its Jira fields written ([JiraHandoverService]): the issue follows
     * their decision to the status the project named for review-ready, whatever the auto-transitions switch says. The only way
     * an issue gets there from Review — the end of a review session no longer moves it, however many approvals are in.
     *
     * A task with no QA phases has nowhere to be handed to, so it makes no move here at all — see
     * [DeliveryTask.hasQaPhases].
     */
    fun onReviewApprovedByOperator(task: DeliveryTask) {
        if (!task.hasQaPhases()) return
        taskJiraStatusService.moveTo(task, JiraStep.REVIEW_READY)
    }

    /**
     * The review monitor's autopilot handed the task over to QA, its Jira fields written: the issue moves to the
     * review-ready status only while auto-transitions are on, as the autopilot's own move always did.
     */
    fun onReviewApprovedByAutopilot(task: DeliveryTask) {
        if (!task.hasQaPhases()) return
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)) return
        taskJiraStatusService.moveTo(task, JiraStep.REVIEW_READY)
    }

    private fun approvalThreshold(): Int = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)

    /**
     * Every repo target has finished its IMPLEMENT work — a pull request, or an implement.md saying why it
     * needed none — and at least one produced a PR. What the card's "Approve anyway" offer is based on.
     * Nothing in this class gates on it any more: it used to hold back the Jira announcement at the end of
     * IMPLEMENT, which [ReviewHandoffService] makes on entering REVIEW instead, where accepting the phase is
     * the gate.
     */
    internal fun implementWorkComplete(task: DeliveryTask): Boolean {
        if (task.repoTargets.none { it.prUrl != null }) return false
        return task.repoTargets.all { target -> target.prUrl != null || implementDocPresent(task.issueKey, target) }
    }

    /**
     * implement.md wherever it now lives. Every read of a FAILED IMPLEMENT's card asks, so the cheaper place comes first: the
     * session's working copy, where a look at the disk reads nothing, and only then the store, which may be across the network.
     */
    private fun implementDocPresent(
        issueKey: String,
        target: DeliveryRepoTarget,
    ): Boolean {
        if (File(workspaceManager.sessionDir(target.repo, target.branch), "docs/$issueKey/implement.md").exists()) return true
        return phaseDocuments.enabled() && documentStore.read(issueKey, target.repo, "implement.md") != null
    }

    /**
     * Task reached the terminal DONE phase — move the Jira issue to the status the project named for "done", close its GitHub
     * issues, and tell its people who approved it ([EventType.TASK_DONE]). A project that named no status has its issue left
     * where it is.
     *
     * The transition itself is made with the portal's shared Jira credentials, so the issue history names the bot as
     * the one who changed the status and the person who decided it is nowhere in Jira; the message is what says who decided
     * it. It names the move only when the portal made one: with automatic transitions off it says just "done".
     */
    fun onTaskDone(task: DeliveryTask) = onTaskDone(task, approvedBy = null)

    /**
     * [onTaskDone], crediting the approval to [approvedBy] when given — a QA person's Approve a QA agent pressed for them
     * ([DeliveryService.approveQaRelayed]) — rather than to whoever makes the call, which is then the agent.
     */
    fun onTaskDone(
        task: DeliveryTask,
        approvedBy: String?,
    ) {
        val doneStatus = deliverySettingsResolver.jiraStatus(JiraStep.DONE)
        val previousStatus = task.jiraStatus
        val actor = approvedBy ?: SecurityContextHolder.getContext().authentication?.name
        // What was actually approved. A dev-tested task has no QA phase, and a ticket saying "QA approved"
        // would name a step that never ran.
        val gate = if (task.hasQaPhases()) "QA" else "Review"
        val moved = doneStatus != null && taskJiraStatusService.moveTo(task, doneStatus)
        val outcome = if (moved) "status ${fromTo(previousStatus, doneStatus!!)}" else "done"
        runCatching { taskNoticesService?.closeIssues(task) }
            .onFailure { logger.warn { "Could not close the GitHub issues of ${task.issueKey}: ${it.message}" } }
        notifierService?.notify(
            NotificationEvent(
                EventType.TASK_DONE,
                task,
                mapOf("gate" to gate, "approver" to (actor ?: "someone the portal did not record"), "outcome" to outcome),
                approver = actor,
                // The task's own issue hears of the end only with the move: one Cruise did not move is not told it is done.
                skip = if (task.inJira && !moved) setOf(ChannelIds.JIRA) else emptySet(),
            ),
        )
    }

    /** `A → B` when the issue was elsewhere before, just `B` when it already was there. */
    private fun fromTo(
        previous: String?,
        now: String,
    ): String = previous?.takeIf { !it.equals(now, ignoreCase = true) }?.let { "$it → $now" } ?: now

    /**
     * A task closed as done by hand ([TaskCloseService]): with [moveJira] a Jira task's own issue goes to the status the project
     * named for done; its GitHub issues are closed, and [note] is told where its people are ([NotifierService]), with the move if it
     * was made. Answers why the issue was not moved when that was asked; null when it was, or nobody asked.
     */
    fun onClosedAsDone(
        task: DeliveryTask,
        note: String,
        moveJira: Boolean,
    ): String? = closed(task, note, moveJira, closeIssues = true)

    /**
     * A task a person took over from Cruise ([TaskCloseService.takeOver]): it goes on by hand, so its Jira issue and its GitHub
     * issues stay as they are; [note] is told where its people are.
     */
    fun onTakenOver(
        task: DeliveryTask,
        note: String,
    ) {
        closed(task, note, moveJira = false, closeIssues = false)
    }

    private fun closed(
        task: DeliveryTask,
        note: String,
        moveJira: Boolean,
        closeIssues: Boolean,
    ): String? {
        var outcome = "done"
        var moved = false
        val refusal =
            if (!moveJira || !task.inJira) {
                null
            } else {
                val doneStatus = deliverySettingsResolver.jiraStatus(JiraStep.DONE)
                val previousStatus = task.jiraStatus
                when {
                    doneStatus == null -> "the project names no Done status in its Jira status map (Project settings → Jira)"
                    !deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true) ->
                        "Auto Jira transitions is off in Project settings → Jira"
                    !taskJiraStatusService.moveTo(task, doneStatus) -> task.jiraTransitionError ?: "Jira would not move the issue to '$doneStatus'"
                    else ->
                        null.also {
                            moved = true
                            outcome = "status ${fromTo(previousStatus, doneStatus)}"
                        }
                }
            }
        if (closeIssues) {
            runCatching { taskNoticesService?.closeIssues(task) }
                .onFailure { logger.warn { "Could not close the GitHub issues of ${task.issueKey}: ${it.message}" } }
        }
        notifierService?.notify(
            NotificationEvent(
                EventType.TASK_CLOSED_BY_HAND,
                task,
                mapOf("note" to note, "outcome" to outcome),
                // The task's own issue hears of it only with the move — never when the Lead said to leave it alone.
                skip = if (task.inJira && !moved) setOf(ChannelIds.JIRA) else emptySet(),
            ),
        )
        return refusal
    }

    // --- Per-target helpers ---

    private fun activateReviewMonitorsIfPossible(task: DeliveryTask) {
        for (target in task.repoTargets) {
            if (target.prUrl != null) {
                target.reviewMonitorActive = true
                target.reviewDocGenerated = false
                target.reviewDocAttempts = 0
                logger.info { "Activated review monitor for ${task.issueKey} (${target.repo})" }
            } else {
                logger.warn { "${task.issueKey} (${target.repo}) has no PR URL — review monitor not activated" }
            }
        }
    }

    /** What [target]'s session wrote to [task]'s log, read whole from the row: its slice from its own start marker on. */
    internal fun scopedSessionLog(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): String {
        val log = taskLog?.text(task) ?: return ""
        // Boundary written by DeliveryService.sessionStartLine — anything after the marker on that line
        // (the timestamp) belongs to this session's slice, which is harmless.
        val marker = sessionStartMarker(target.repo, task.phase)
        val idx = log.lastIndexOf(marker)
        return if (idx >= 0) log.substring(idx + marker.length) else log
    }

    private fun extractInsights(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        sessionLog: String,
    ) {
        if (sessionLog.isBlank()) return
        val regex =
            Regex(
                "=== SKILL INSIGHT ===\\s*source:\\s*(\\S+)\\s*summary:\\s*([\\s\\S]*?)=== END INSIGHT ===",
                RegexOption.MULTILINE,
            )
        val matches = regex.findAll(sessionLog).toList()
        if (matches.isEmpty()) return

        // De-dup against (a) what we've already seen *in this call* and (b) what's persisted in DB.
        // Using only the in-memory `task.insights` collection turned out to be unreliable across
        // session re-runs and feedback loops (Hibernate's eager-fetched bag was returning a stale
        // snapshot that didn't reflect rows persisted by a previous run).
        val seenInThisCall = mutableSetOf<Triple<String, String, String>>()
        var added = 0
        for (match in matches) {
            val skill = match.groupValues[1].trim()
            val summary = match.groupValues[2].trim()
            if (summary.isEmpty()) continue
            val taggedSource = "$skill (${target.repo})"
            val key = Triple(task.phase.name, taggedSource, summary)
            if (!seenInThisCall.add(key)) continue
            if (insightRepository.existsByTaskIdAndPhaseAndSourceAndSummary(task.id!!, task.phase, taggedSource, summary)) continue
            task.insights.add(
                DeliveryInsight(
                    taskId = task.id!!,
                    phase = task.phase,
                    source = taggedSource,
                    summary = summary,
                ),
            )
            added++
        }
        logger.info { "Parsed ${matches.size} skill insight block(s) from ${task.issueKey} ${task.phase} (${target.repo}) log; added=$added" }
    }

    private fun commitAndPushDocs(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        message: String,
    ) {
        val repo = target.repo
        val branch = target.branch
        // The session's on-disk work lives in its worktree, already on the branch.
        val repoDir = workspaceManager.sessionDir(repo, branch)
        val docsDir = File(repoDir, "docs/${task.issueKey}")
        if (!docsDir.exists() && !phaseDocuments.enabled()) {
            logger.info { "No docs directory for ${task.issueKey} in $repo — skipping commit" }
            return
        }
        try {
            // The documents are about to be committed: an exclusion left from when the branch was not a target — the
            // setting can change while a phase runs — would make `git add` refuse them, and the push below never happen.
            if (storageTargets.git()) workspaceManager.excludeDocuments(repo, task.issueKey, excluded = false)
            // Never commit docs onto the wrong branch: if the worktree is gone and we fell back
            // to the (base-parked) main clone, skip instead of polluting the base branch.
            val head = runGit(repoDir, "rev-parse", "--abbrev-ref", "HEAD").trim()
            if (head != branch) {
                logger.warn { "Docs commit skipped for ${task.issueKey} ($repo): $repoDir is on '$head', not '$branch'" }
                return
            }
            // When the branch is not a target, documents are not part of it at all — the directory is
            // locally excluded and `git add` would be refused. The push below still matters: it creates the
            // remote branch and carries whatever code commits the session left behind.
            if (storageTargets.git()) {
                runGit(repoDir, "add", "docs/${task.issueKey}/")
                val pendingChanges = runGit(repoDir, "status", "--porcelain", "docs/${task.issueKey}/").isNotBlank()
                if (pendingChanges) {
                    // -c user.*, not --author: the commit carries ONE identity (author and committer), the one
                    // this work runs under — a split renders on GitHub as "X authored and Y committed".
                    runGit(repoDir, *TaskGitHubIdentityService.gitIdentityFlags(), "commit", "-m", "${task.issueKey}: $message")
                    logger.info { "Created docs commit for ${task.issueKey} in $repo" }
                } else {
                    logger.info { "No new docs changes for ${task.issueKey} ($repo) — will push any existing local commits" }
                }
            }
            pushBranch(repoDir, branch)
            // First push also creates the remote branch on GitHub.
            target.branchCreated = true
            logger.info { "Pushed docs for ${task.issueKey} in $repo" }
        } catch (e: Exception) {
            logger.warn { "Failed to commit/push docs for ${task.issueKey} ($repo): ${e.message}" }
            // A push GitHub refused is not a hiccup: nothing of this phase reached the remote, so it has to
            // fail out loud rather than leave a phase that looks finished with an empty branch behind it.
            GitHubAuthTrouble.inOutput(e.message ?: "")?.let { evidence ->
                taskGitHubTroubleService.record(
                    task,
                    GitHubAuthTrouble.explainOutput(evidence, repo, TaskGitHubIdentityService.currentTokenOwner()),
                    failPhase = true,
                )
            }
        }
    }

    /**
     * The GitHub token in force for a git command — the owner's inside [TaskGitHubIdentityService.onBehalfOfOwner], the portal's
     * otherwise, null when none is configured.
     *
     * Every git operation that talks to the remote needs it ([GitExecutor.run] hands it over through [GitCredentials]).
     * Without it git falls through to whatever credential the container's `HOME` happens to hold — which is one shared
     * account for every task, and not the person the work belongs to. [what] only names the operation in the warning.
     */
    private fun gitToken(what: String): String? {
        val token = credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)
        if (token == null) logger.warn { "GITHUB_TOKEN not configured — $what will likely be refused" }
        return token
    }

    private fun pushBranch(
        repoDir: File,
        branch: String,
    ) {
        val result = gitExecutor.run(repoDir, listOf("push", "origin", branch), gitToken("the push of $branch"))
        // Thrown, not logged: the caller reads this message with GitHubAuthTrouble to tell a refused token
        // from an ordinary git failure, and fails the phase on the former.
        if (!result.ok) {
            throw RuntimeException("git push origin $branch failed (exit ${result.exitCode}): ${result.output}")
        }
    }

    /**
     * Runs a git command that stays in [dir] (rev-parse, add, status, commit) through [gitExecutor], under its time limit: a
     * git that hangs is stopped there and answered as a failure, instead of holding the phase's completion for good. Throws
     * on failure, its arguments in the message with any Authorization header masked.
     */
    private fun runGit(
        dir: File,
        vararg args: String,
    ): String {
        val result = gitExecutor.run(dir, args.toList())
        if (!result.ok) {
            val scrubbed = args.joinToString(" ").replace(Regex("Authorization: Basic [A-Za-z0-9+/=]+"), "Authorization: Basic ***")
            throw RuntimeException("git $scrubbed failed (exit ${result.exitCode}): ${result.output}")
        }
        return result.output
    }
}
