package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarificationComment
import com.synder.cruise.delivery.domain.QaClarificationComments
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.SyncResult
import com.synder.cruise.delivery.github.IntakeLock
import com.synder.cruise.delivery.github.TrackerRefs
import com.synder.cruise.delivery.github.service.TaskLinkerService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.IssueRef
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

@Service
class DeliveryJiraSyncService(
    private val repository: DeliveryTaskRepository,
    private val jiraClient: JiraClient,
    private val deliveryQueueService: DeliveryQueueService,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val phasesResolver: DeliveryPhasesResolver,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val reworkTriageService: ReworkTriageService,
    // Lazy for the same reason QaAgentService has it: DeliveryService sits upstream of half the services this one
    // already depends on, and the only thing needed from it here is the close.
    @Lazy private val deliveryService: DeliveryService,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val sources: SourceSettings,
    /** One piece of work, one task. Null only in tests that build the service by hand: no linking. */
    private val taskLinkerService: TaskLinkerService? = null,
    private val taskLinks: TaskLinkRepository? = null,
    private val intakeLock: IntakeLock? = null,
    private val portalLinks: PortalLinks? = null,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    /** The projects whose sync found no Jira project to import from, each said once ([jiraProjectChosen]). */
    private val withoutJiraProject = ConcurrentHashMap.newKeySet<UUID>()

    /** Where a project with no Jira project is said: the log, at INFO. A test swaps in its own function. */
    internal var noJiraProject: (String) -> Unit = { message -> logger.info { message } }

    fun scheduledSync() {
        if (!deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)) return
        try {
            if (jiraProjectChosen()) {
                val result = intakeLock?.forProject { syncFromJira() } ?: syncFromJira()
                if (result.created > 0) {
                    logger.info {
                        "Jira sync: created ${result.created} new delivery tasks (${result.skipped} skipped, ${result.total} total in Jira)"
                    }
                }
            }
        } catch (e: Exception) {
            logger.warn { "Jira sync failed: ${e.message}" }
        }
        try {
            refreshActiveTasks()
        } catch (e: Exception) {
            logger.warn { "refreshActiveTasks failed: ${e.message}" }
        }
        try {
            deliveryQaBugfixService.scan()
        } catch (e: Exception) {
            logger.warn { "qa-bugfix scan failed: ${e.message}" }
        }
        // Replaced the automatic qa-comment rework scan, which answered the same signal — a task in
        // Rework with new comments — by committing to the open pull request and staying in QA. One
        // signal, one behaviour: the triage takes the task back to IMPLEMENT with what it found, and
        // says so on the card when it finds nothing. The manual "Changes by review" button still runs
        // the old path, because that is a person asking for it rather than a loop deciding.
        try {
            reworkTriageService.scan()
        } catch (e: Exception) {
            logger.warn { "rework-triage scan failed: ${e.message}" }
        }
    }

    /**
     * Whether the project being synced names its Jira project. One a manager has just made names none until its settings do:
     * its sync imports nothing — said once, at INFO, until it names one, instead of a warning every tick — and still refreshes
     * and scans the tasks it has.
     */
    private fun jiraProjectChosen(): Boolean {
        val project = TenantContext.get()?.projectId ?: Tenant.NO_PROJECT
        val chosen =
            try {
                deliverySettingsResolver.jiraProjectKey()
                true
            } catch (_: IllegalStateException) {
                false
            }
        if (chosen) {
            withoutJiraProject.remove(project)
        } else if (withoutJiraProject.add(project)) {
            noJiraProject("Jira sync: project $project names no Jira project (${DeliverySettingKeys.JIRA_PROJECT_KEY}), so it imports no issues")
        }
        return chosen
    }

    /**
     * Refreshes `testServer`, `jiraStatus`, the assignee, the labels and the QA-field tester for in-flight
     * tasks from Jira. Batches keys into `key in (...)` searches of <=50. Keeps the portal's JIRA STATUS column
     * live while a task is in flight (e.g. the QA team moving the issue through statuses during QA).
     *
     * A closed task is read too while it still carries a refused Jira move: closing is the last move the portal makes,
     * so without this the note would stay on the card for good, after somebody had long moved or closed the issue.
     *
     * Two things act on what was read, once the mirror is saved:
     * - a task a QA agent handed to people ([DeliveryTask.qaHandedOverAt]) whose issue reached the mapped done
     *   status is closed through [DeliveryService.closeOnJiraDone] — the decision was made in Jira;
     * - a task waiting on a QA agent's question ([QaVerdict.NEED_CLARIFICATION]) has its issue's comments read,
     *   and the first human one newer than the question answers it ([detectClarificationAnswer]).
     */
    fun refreshActiveTasks() {
        // Tasks made in Cruise have no issue to mirror — and a key Jira does not know fails the whole search.
        val refreshable =
            repository.findByPhaseIn(REFRESHABLE_PHASES) +
                repository.findByPhaseAndJiraTransitionErrorIsNotNull(DeliveryPhase.DONE)
        val tasks = refreshable.filter { it.inJira }
        // A task with no Jira issue of its own may have one linked as the same work: only its status is mirrored —
        // its labels and assignee are the task's tracker's, not that issue's.
        val linkedByKey = linkedJiraIssues(refreshable.filterNot { it.inJira })
        if (tasks.isEmpty() && linkedByKey.isEmpty()) return
        // The status that closes a handed-over task, as the project named it; with none named, none closes by itself.
        val doneStatus = deliverySettingsResolver.jiraStatus(JiraStep.DONE)
        val byKey = tasks.associateBy { it.issueKey }
        (byKey.keys + linkedByKey.keys).chunked(50).forEach { chunk ->
            val issues =
                try {
                    jiraClient
                        .searchIssues(
                            "key in (${chunk.joinToString(",") { JiraClient.jqlValue(it) }})",
                            maxResults = chunk.size,
                        ).issues
                } catch (e: Exception) {
                    logger.warn { "refreshActiveTasks: Jira fetch failed for ${chunk.size} keys: ${e.message}" }
                    return@forEach
                }
            for (issue in issues) {
                linkedByKey[issue.key]?.id?.let { id ->
                    runCatching { taskWriter.update(id) { task -> task.jiraStatus = issue.status } }
                        .onFailure { logger.warn { "refreshActiveTasks: ${issue.key}'s status not mirrored this cycle: ${it.message}" } }
                }
                val listed = byKey[issue.key] ?: continue
                // One task's failure (a re-load or a save throwing) must not cost the rest of the pass their refresh.
                try {
                    // Compared and written on the task as it is now. The search above took seconds, and saving the
                    // copy listed before it would overwrite whatever was written meanwhile — a QA agent's hand-over or
                    // question, a person's Approve — and, through the clarification collection's orphan removal,
                    // delete a question row added in that window.
                    val task = listed.id?.let { id -> taskWriter.update(id) { task -> mirror(task, issue) } } ?: continue

                    // Exclusive with the answer detection below: a handed-over task never carries NEED_CLARIFICATION,
                    // and the close just wrote its own copy of the row. The detection runs only while the question still
                    // holds the task: a person approving the phase past an open question moves on without it (the
                    // result endpoint and the queue agree on this rule).
                    if (task.qaHandedOverAt != null &&
                        task.phase.isQaPhase &&
                        doneStatus != null &&
                        issue.status.trim().equals(doneStatus, ignoreCase = true)
                    ) {
                        // The close is audited; calling it only to be refused would write a FAILURE row every cycle.
                        if (task.phaseStatus == PhaseStatus.WAITING_APPROVAL || task.phaseStatus == PhaseStatus.COMPLETED) {
                            closeHandedOverTask(task, issue.status)
                        } else {
                            logger.info {
                                "refreshActiveTasks: ${task.issueKey} reached ${issue.status} in Jira but is ${task.phaseStatus} — " +
                                    "waiting for the QA phase to settle"
                            }
                        }
                    } else if (task.qaAgentResolution == QaVerdict.NEED_CLARIFICATION &&
                        task.qaAgentResolutionPhase == task.phase &&
                        task.phase.isQaPhase
                    ) {
                        detectClarificationAnswer(task)
                    }
                } catch (e: Exception) {
                    logger.warn { "refreshActiveTasks: ${issue.key} could not be refreshed this cycle: ${e.message}" }
                }
            }
        }
    }

    /** The Jira issue linked to each of [tasks] as the same work (its first JIRA link), by key; empty without links. */
    private fun linkedJiraIssues(tasks: List<DeliveryTask>): Map<String, DeliveryTask> {
        val links = taskLinks ?: return emptyMap()
        if (tasks.isEmpty() || !links.existsByProvider(LinkProvider.JIRA)) return emptyMap()
        val byId = tasks.associateBy { it.id }
        return links
            .findByTaskIdIn(tasks.mapNotNull { it.id })
            .filter { it.provider == LinkProvider.JIRA }
            .sortedBy { it.createdAt }
            .distinctBy { it.taskId }
            .mapNotNull { link -> byId[link.taskId]?.let { link.externalId to it } }
            .toMap()
    }

    /** What Jira says about the issue, onto [task] where it says something else; answers [task]. */
    private fun mirror(
        task: DeliveryTask,
        issue: JiraIssue,
    ): DeliveryTask {
        task.testServer = issue.testServer
        task.assignee = issue.assignee
        task.assigneeEmail = issue.assigneeEmail
        // Labels decide who may start QA on this task, so a label added or removed in Jira has to
        // reach the portal — mirrored here exactly like the status beside it.
        task.jiraLabels = issue.labels.joinToString(",").ifBlank { null }
        // The QA field names who is testing; the card shows it on a task a QA agent handed to people.
        task.qaTester = issue.qaUsers.joinToString(",").ifBlank { null }
        if (task.jiraStatus != issue.status) {
            task.jiraStatus = issue.status
            // Someone moved the issue (very likely the fix for a failed transition) — the note is stale.
            task.jiraTransitionError = null
        }
        // A closed task whose issue is closed in Jira too has nothing left to move. The closing move is refused just the
        // same when the issue is already past the done status — Done, say — so this is often the only thing that answers it.
        if (task.phase == DeliveryPhase.DONE && issue.statusCategory.equals(STATUS_CATEGORY_DONE, ignoreCase = true)) {
            task.jiraTransitionError = null
        }
        return task
    }

    /** The one automatic close in the portal, fenced to handed-over tasks; a refusal waits for the next cycle. */
    private fun closeHandedOverTask(
        task: DeliveryTask,
        status: String,
    ) {
        try {
            deliveryService.closeOnJiraDone(task.id!!, status)
        } catch (e: Exception) {
            logger.warn { "refreshActiveTasks: ${task.issueKey} reached $status in Jira but could not be closed yet: ${e.message}" }
        }
    }

    /**
     * Reads the issue's comments and treats the first human one newer than the posted question as the answer:
     * who and when go on the round, every such comment is kept for the agent, and the verdict is cleared so
     * the task is offered again. Jira's own `created` is compared with the comment the question became, so
     * the portal's clock never has to agree with Jira's; only a question that never reached Jira falls back
     * to the portal's `askedAt`.
     *
     * Jira first, then re-load, then write — the same rule the agent flows follow. Reading the comments takes
     * seconds, and an agent may hand the task over (NEED_HUMAN) meanwhile; writing the instance loaded before
     * the call would revert that hand-over. So the task is re-loaded after the read, the answer is written
     * only if the same round is still open and still holds the task, and otherwise left for the next cycle.
     */
    private fun detectClarificationAnswer(task: DeliveryTask) {
        val open = task.openClarification() ?: return
        val comments =
            try {
                jiraClient.getComments(task.issueKey, max = sources.jira().comments.clarification)
            } catch (e: Exception) {
                logger.warn { "refreshActiveTasks: could not read comments of ${task.issueKey}: ${e.message}" }
                return
            }
        val baseline = open.baseline
        val answers =
            comments.filter { c ->
                !DeliveryBotComment.isBot(c) && c.created?.isAfter(baseline) == true
            }
        if (answers.isEmpty()) return

        val first = answers.first()
        val answered =
            taskWriter.update(task.id!!) { fresh ->
                val freshOpen =
                    fresh.openClarification()?.takeIf { it.round == open.round }?.takeIf {
                        fresh.qaAgentResolution == QaVerdict.NEED_CLARIFICATION &&
                            fresh.qaAgentResolutionPhase == fresh.phase &&
                            fresh.qaHandedOverAt == null
                    } ?: return@update false
                freshOpen.answeredAt = first.created
                freshOpen.answeredBy = first.author
                freshOpen.answerComments =
                    QaClarificationComments.encode(answers.map { QaClarificationComment(it.author, it.created, it.text) })
                fresh.clearQaAgentVerdict()
                taskLog.append(fresh, "\n--- QA CLARIFICATION ANSWERED by ${first.author ?: "someone"} — back in the QA agent queue ---\n")
                true
            } == true
        if (!answered) {
            logger.info {
                "refreshActiveTasks: ${task.issueKey} moved on while its comments were being read; the answer is left for the next cycle"
            }
            return
        }
        logger.info { "refreshActiveTasks: ${task.issueKey} round ${open.round} answered by ${first.author}; offered to QA agents again" }
    }

    @Transactional
    fun syncFromJira(): SyncResult {
        val projectKey = deliverySettingsResolver.jiraProjectKey()
        val readyStatus = deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "").trim()
        val syncLabel = deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "").trim()
        // Which status means "ready" is the project's to say: with none named, nothing is searched for — not every issue of
        // the project, and not another workflow's status.
        if (readyStatus.isEmpty()) {
            return SyncResult(
                created = 0,
                skipped = 0,
                total = 0,
                projectKey = projectKey,
                readyStatus = "",
                syncLabel = syncLabel.ifEmpty { null },
                warnings = listOf(NO_READY_STATUS),
            )
        }
        // In the JQL, not post-filtered: the search window is 50 issues, and a board where most ready
        // issues are not labeled would fill it with issues the sync then throws away — the labeled ones
        // behind them would never be seen. `labels = X` is exact-match and an unknown label is an empty
        // result, not a Jira 400, so it is safe in the query (unlike issue types — see exclusionReason).
        val labelClause = if (syncLabel.isEmpty()) "" else "AND labels = ${JiraClient.jqlValue(syncLabel)} "
        val jql =
            "project = ${JiraClient.jqlValue(projectKey)} AND status = ${JiraClient.jqlValue(readyStatus)} " +
                labelClause +
                "AND type != Epic ORDER BY created DESC"
        val result = jiraClient.searchIssues(jql, maxResults = 50)

        var created = 0
        var skipped = 0
        var excluded = 0
        var linked = 0
        val warnings = mutableListOf<String>()

        for (issue in result.issues) {
            // "Is this ours at all" comes before "do we have it already", so an ignored issue is reported as
            // ignored rather than quietly counted among the existing ones.
            val exclusion = exclusionReason(issue)
            if (exclusion != null) {
                excluded++
                logger.info { "Jira sync: ignoring ${issue.key} — $exclusion" }
                continue
            }
            if (repository.existsByIssueKey(issue.key) || taskLinkerService?.linkedTask(LinkProvider.JIRA, issue.key) != null) {
                skipped++
                continue
            }
            // The issue may be a GitHub task's work, by the GitHub issue it names: linked to that task, not made
            // a second one; named by several, left for a person.
            when (val decision = gitHubWork(issue)) {
                is TaskLinkerService.Decision.Link -> {
                    linkToGitHubTask(decision.task, issue.key)
                    linked++
                    continue
                }
                is TaskLinkerService.Decision.Many -> {
                    warnings += "${issue.key} names ${decision.tasks.joinToString { it.issueKey }}: link it to one of them on its card"
                    continue
                }
                TaskLinkerService.Decision.New -> Unit
            }

            val repos =
                issue.affectedProjects
                    .map { it.replace('_', '-') }
                    .filter { it.isNotBlank() }
                    .distinct()
            val branch = branchName(issue.key, issue.summary)
            val phases = phasesResolver.phasesFor(issue.issueType, issue.labels)

            val task =
                DeliveryTask(
                    issueKey = issue.key,
                    summary = issue.summary,
                    issueType = issue.issueType,
                    phases = phases.joinToString(",") { it.name },
                    phase = phases.first(),
                    phaseStatus = PhaseStatus.PENDING,
                    startedBy = SYNC_ACTOR,
                    startedAt = Instant.now(),
                    assignee = issue.assignee,
                    assigneeEmail = issue.assigneeEmail,
                    jiraLabels = issue.labels.joinToString(",").ifBlank { null },
                )
            taskWriter.create(task) { stored ->
                for (repo in repos) {
                    stored.repoTargets.add(
                        DeliveryRepoTarget(
                            taskId = stored.id!!,
                            repo = repo,
                            branch = branch,
                        ),
                    )
                }
            }
            created++
            logger.info { "Auto-created delivery task for ${issue.key}: ${issue.summary} (repos: $repos)" }

            // Auto-enqueue for Research if enabled. An issue with no "Affected Projects" produces a task
            // with no repositories, which enqueue refuses — that must not abort the whole sync run.
            if (deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_START_ENABLED, false) && task.id != null) {
                runCatching { deliveryQueueService.enqueue(task.id!!) }
                    .onFailure { logger.warn { "Auto-start skipped for ${issue.key}: ${it.message}" } }
            }
        }

        return SyncResult(
            created = created,
            skipped = skipped,
            excluded = excluded,
            total = result.issues.size,
            projectKey = projectKey,
            readyStatus = readyStatus,
            syncLabel = syncLabel.ifEmpty { null },
            linked = linked,
            warnings = warnings,
        )
    }

    /**
     * Whether Jira issue [issue] is a GitHub task's work: the GitHub issues its text and Web links name ([TrackerRefs]), as
     * the linker decides. Only a project with GitHub links asks — every other one would pay a Jira call per new issue for
     * nothing — and an unreadable Web link list counts as none.
     */
    private fun gitHubWork(issue: JiraIssue): TaskLinkerService.Decision {
        val linker = taskLinkerService ?: return TaskLinkerService.Decision.New
        if (taskLinks?.existsByProvider(LinkProvider.GITHUB) != true) return TaskLinkerService.Decision.New
        val webLinks =
            runCatching { jiraClient.getRemoteLinks(issue.key).map { it.url } }
                .onFailure { logger.warn { "Jira sync: Web links of ${issue.key} unreadable — ${it.message}" } }
                .getOrDefault(emptyList())
        val refs = TrackerRefs.inJiraIssue(issue.description, webLinks)
        // A Jira issue naming a Jira task's GitHub issue is Jira's own business — its issue links say so — not one task.
        return if (refs.none) TaskLinkerService.Decision.New else linker.decide(LinkProvider.JIRA, issue.key, refs) { !it.inJira }
    }

    /** Jira issue [issueKey] is GitHub task [task]'s work: a further link, a line in its log, and a comment on the issue. */
    private fun linkToGitHubTask(
        task: DeliveryTask,
        issueKey: String,
    ) {
        val browse = runCatching { jiraClient.browseBaseUrl() }.getOrNull()
        taskLinkerService!!.link(task, LinkProvider.JIRA, issueKey, browse?.let { "${it.trimEnd('/')}/$issueKey" }, SYNC_ACTOR)
        taskLog.append(task, "\n--- Jira issue $issueKey is this task's work too: linked to it ---\n")
        notifierService?.notify(NotificationEvent(EventType.TASK_LINKED, task, subject = IssueRef(LinkProvider.JIRA, issueKey)))
    }

    private fun branchName(
        issueKey: String,
        summary: String?,
    ): String {
        val marker = deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")
        val slug = slugify(summary ?: "")
        return if (slug.isBlank()) "$issueKey-$marker" else "$issueKey-$marker-$slug"
    }

    private fun slugify(text: String): String {
        val cleaned =
            text
                .lowercase()
                .replace(Regex("^\\s*clone\\s*[-:]+\\s*"), "")
                .replace(Regex("^\\s*clone\\s+of\\s+"), "")
                .replace(Regex("[^a-z0-9\\s-]"), "")
                .replace(Regex("\\s+"), "-")
                .replace(Regex("-+"), "-")
                .trim('-')
        val slugMax = deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)
        return cleaned.take(slugMax).trim('-')
    }

    companion object {
        /** Who the Jira sync is when it makes a task or links an issue. */
        const val SYNC_ACTOR = "jira-sync"

        /** What a sync says when the project has not named the status its ready issues are in: nothing was searched for. */
        const val NO_READY_STATUS =
            "Nothing was taken from Jira: the project has not named the status its ready issues are in. " +
                "Choose it in Project settings → Jira → Jira ready status."

        /**
         * Every phase a task can sit in while still in flight. It used to start at IMPLEMENT (where the Test
         * server field first matters), but that left `jiraStatus` stale for earlier phases — and with the
         * manual status picker gone, reading Jira back is the only way a hand-made fix becomes visible.
         */
        val REFRESHABLE_PHASES = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }

        /** Jira's key for the status category of closed issues ([JiraIssue.statusCategory]). */
        private const val STATUS_CATEGORY_DONE = "done"

        /** Marker in the summary for issues the pipeline must leave alone. */
        private const val POLICY_MARKER = "[POLICY]"

        /** Issue types the pipeline never owns as a task of its own, lower-cased. */
        private val EXCLUDED_ISSUE_TYPES = setOf("acceptance bug")

        /**
         * Why this issue must not become a delivery task, or null when it may.
         *
         * Filtered here rather than in the JQL on purpose: `summary !~` matches tokenised words, so it would
         * both miss the brackets and catch any title mentioning policy, and naming an issue type the project
         * does not have makes Jira reject the whole query — one missing type would stop the sync dead.
         */
        fun exclusionReason(issue: JiraIssue): String? =
            when {
                issue.summary.contains(POLICY_MARKER, ignoreCase = true) -> "$POLICY_MARKER in the summary"
                issue.issueType.trim().lowercase() in EXCLUDED_ISSUE_TYPES ->
                    // These arrive under a task and are delivered from its Bugs tab, not on their own.
                    "issue type '${issue.issueType}'"
                else -> null
            }
    }
}
