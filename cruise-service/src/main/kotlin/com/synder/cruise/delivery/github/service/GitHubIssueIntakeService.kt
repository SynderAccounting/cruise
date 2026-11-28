package com.synder.cruise.delivery.github.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.LinkState
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.dto.GitHubSyncResult
import com.synder.cruise.delivery.github.GitHubIntakeSettings
import com.synder.cruise.delivery.github.IntakeLock
import com.synder.cruise.delivery.github.TrackerRefs
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssue
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.IssueRef
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The project's GitHub intake. The open issues of each of its repositories — those carrying
 * the project's label ([GitHubIntakeSettings.label]) when it has one — become its tasks: an issue some task has already is skipped;
 * an issue that is an existing task's work by its references ([TaskLinkerService]) is linked to that task; an issue several tasks
 * claim is left for a person; any other becomes a task of the project's own key, reporting to the issue. Each issue taken
 * hears where it went, in a comment under the portal's GitHub identity.
 */
@Service
class GitHubIssueIntakeService(
    private val intakeSettings: GitHubIntakeSettings,
    private val settings: DeliverySettingsResolver,
    private val gitHub: GitHubClient,
    // Lazy: DeliveryService sits upstream of much of what an intake touches; all that is needed of it here is the making.
    @Lazy private val deliveryService: DeliveryService,
    private val taskLinkerService: TaskLinkerService,
    private val taskLog: TaskLog,
    private val portalLinks: PortalLinks,
    @Lazy private val deliveryQueueService: DeliveryQueueService,
    private val intakeLock: IntakeLock,
    private val links: TaskLinkRepository,
    private val tasks: DeliveryTaskRepository,
    private val jira: JiraClient,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    /**
     * The scheduled run, once per project per Jira-sync tick: the intake where the project takes GitHub issues, then — where it
     * has GitHub links at all — what became of the issues its unfinished tasks are linked to. Both under the project's
     * [IntakeLock], so a webhook's pass for the project never runs beside it.
     */
    fun scheduledSync() = intakeLock.forProject { pass() }

    /**
     * The same pass for the GitHub App's webhook, only when no other intake of the project runs: false when one
     * does, and the caller tries again later rather than wait.
     */
    fun webhookPass(): Boolean = intakeLock.tryForProject { pass() }

    private fun pass() {
        if (intakeSettings.enabled()) {
            try {
                val result = sync()
                if (result.created > 0 || result.linked > 0) {
                    logger.info { "GitHub intake: ${result.created} tasks made, ${result.linked} issues linked, ${result.skipped} had" }
                }
            } catch (e: Exception) {
                logger.warn { "GitHub intake failed: ${e.message}" }
            }
        }
        try {
            refreshLinks()
        } catch (e: Exception) {
            logger.warn { "GitHub link refresh failed: ${e.message}" }
        }
    }

    /**
     * Reads each GitHub issue an unfinished task is linked to and records what it is now: open, closed, or gone (deleted, out
     * of reach). A task whose own issue was closed or went away while it runs says so in its log, once — its card and the
     * dashboard then show it needs a person; the task itself is not stopped. An issue that cannot be read now keeps its state.
     */
    fun refreshLinks() {
        if (!links.existsByProvider(LinkProvider.GITHUB)) return
        val active = tasks.findByPhaseNot(DeliveryPhase.DONE).associateBy { it.id!! }
        if (active.isEmpty()) return
        for (link in links.findByTaskIdIn(active.keys).filter { it.provider == LinkProvider.GITHUB }) {
            try {
                refresh(link, active)
            } catch (e: Exception) {
                logger.debug { "GitHub link ${link.externalId} not refreshed this tick: ${e.message}" }
            }
        }
    }

    /**
     * One link's issue read and its state written — alone, so a link unlinked or moved by a fold meanwhile is not undone. An
     * issue that cannot be read now keeps its state.
     */
    private fun refresh(
        link: TaskLink,
        active: Map<UUID, DeliveryTask>,
    ) {
        val ref = GitHubIssueRef.parse(link.externalId) ?: return
        val state =
            TaskGitHubIdentityService
                .asPortal { gitHub.getIssue(ref.org, ref.repo, ref.number) }
                ?.let { if (it.open) LinkState.OPEN else LinkState.CLOSED }
                ?: LinkState.GONE
        // A merged pull request closes the issue on its own (`Closes org/repo#n`): that is the work landing, not the issue
        // taken away from under it.
        val landed = active[link.taskId]?.repoTargets?.any { it.prState.equals(MERGED, ignoreCase = true) } == true
        if (state != link.state && link.primary && state != LinkState.OPEN && !landed) {
            active[link.taskId]?.let { task ->
                taskLog.append(
                    task,
                    "\n--- GitHub issue $ref was ${if (state == LinkState.GONE) "deleted" else "closed"} while the task runs: it needs a person ---\n",
                )
            }
        }
        links.updateState(link.id!!, state, Instant.now())
    }

    /** One pass over the project's repositories. The caller holds the project's [IntakeLock]. */
    fun sync(): GitHubSyncResult {
        val org = GitHubOrgName.require(settings)
        val label = intakeSettings.label()
        val jiraKey = runCatching { settings.jiraProjectKey() }.getOrNull()
        val repos = deliveryService.availableRepos()
        var created = 0
        var linked = 0
        var skipped = 0
        var total = 0
        val warnings = mutableListOf<String>()
        for (repo in repos) {
            val issues =
                try {
                    gitHub.listOpenIssues(org, repo, label)
                } catch (e: Exception) {
                    warnings += "$org/$repo could not be read: ${e.message}"
                    continue
                }
            for (issue in issues) {
                total++
                val ref = GitHubIssueRef(org, repo, issue.number)
                if (taskLinkerService.linkedTask(LinkProvider.GITHUB, ref.toString()) != null) {
                    skipped++
                    continue
                }
                val refs = TrackerRefs.inGitHubIssue(issue.title, issue.body, jiraKey)
                when (val decision = taskLinkerService.decide(LinkProvider.GITHUB, ref.toString(), refs)) {
                    TaskLinkerService.Decision.New -> {
                        take(issue, ref, refs)
                        created++
                    }
                    is TaskLinkerService.Decision.Link -> {
                        linkTo(decision.task, issue, ref)
                        linked++
                    }
                    is TaskLinkerService.Decision.Many ->
                        warnings += "$ref names ${decision.tasks.joinToString { it.issueKey }}: link it to one of them on its card"
                }
            }
        }
        return GitHubSyncResult(created, linked, skipped, total, label, repos, warnings)
    }

    /** [issue] made a task of its own, which starts at once when the project starts what it takes. */
    private fun take(
        issue: GitHubIssue,
        ref: GitHubIssueRef,
        refs: TrackerRefs,
    ) {
        val task = deliveryService.createFromGitHub(issue, ref, intakeSettings.typeOf(issue.labels), STARTED_BY)
        linkOpenJiraIssues(task, refs)
        if (refs.weak.isNotEmpty()) {
            taskLog.append(
                task,
                "\n--- $ref mentions ${refs.weak.joinToString(", ")} in passing: if one of them is this work, link it on the card ---\n",
            )
        }
        tell(task, ref, EventType.TASK_PICKED_UP)
        if (settings.getBoolean(DeliverySettingKeys.AUTO_START_ENABLED, false)) {
            runCatching {
                deliveryQueueService.enqueue(
                    task.id!!,
                )
            }.onFailure { logger.warn { "Auto-start skipped for ${task.issueKey}: ${it.message}" } }
        }
    }

    /**
     * The Jira issues the new GitHub task's issue names strongly that are no task yet: each one that exists
     * and is not done in Jira is the same work, linked to [task] now — so the Jira sync, when that issue is ready, finds it
     * taken instead of making a second task. A done issue is old work, and a key Jira does not know names nothing.
     */
    private fun linkOpenJiraIssues(
        task: DeliveryTask,
        refs: TrackerRefs,
    ) {
        for (key in refs.jira) {
            if (tasks.findByIssueKey(key) != null || taskLinkerService.linkedTask(LinkProvider.JIRA, key) != null) continue
            val jiraIssue = runCatching { jira.getIssue(key) }.getOrNull() ?: continue
            if (jiraIssue.statusCategory.equals("done", ignoreCase = true)) continue
            val url = runCatching { "${jira.browseBaseUrl().trimEnd('/')}/$key" }.getOrNull()
            runCatching { taskLinkerService.link(task, LinkProvider.JIRA, key, url, STARTED_BY) }
                .onSuccess { taskLog.append(task, "\n--- Jira issue $key, which the GitHub issue names, is this task's work too: linked ---\n") }
                .onFailure { logger.warn { "Could not link $key to ${task.issueKey}: ${it.message}" } }
        }
    }

    /** [issue] is [task]'s work too: a further link, a line in its log, and a word on the issue. */
    private fun linkTo(
        task: DeliveryTask,
        issue: GitHubIssue,
        ref: GitHubIssueRef,
    ) {
        taskLinkerService.link(task, LinkProvider.GITHUB, ref.toString(), issue.htmlUrl, STARTED_BY)
        taskLog.append(task, "\n--- GitHub issue $ref is this task's work too: linked to it ---\n")
        tell(task, ref, EventType.TASK_LINKED)
    }

    /** Tells issue [ref] where it went ([event]); a refusal is a line in the task's log, not a failed intake. */
    private fun tell(
        task: DeliveryTask,
        ref: GitHubIssueRef,
        event: EventType,
    ) {
        notifierService?.notify(NotificationEvent(event, task, subject = IssueRef(LinkProvider.GITHUB, ref.toString())))
    }

    companion object {
        /** Who made a task the intake took — the task's `startedBy` and its links' `linked_by`. */
        const val STARTED_BY = "github-sync"

        /** What the PR Info snapshot says of a merged pull request (`delivery_repo_targets.pr_state`). */
        private const val MERGED = "MERGED"
    }
}
