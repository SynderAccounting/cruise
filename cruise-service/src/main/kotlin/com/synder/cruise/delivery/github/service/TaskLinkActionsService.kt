package com.synder.cruise.delivery.github.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskLinkRejection
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.github.IntakeLock
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRejectionRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.IssueRef
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * What a person does with a task's links on its card — where the linker could not decide alone:
 * - [link]: this item is this task's work too (an issue several tasks claimed, or one nothing named);
 * - [unlink]: that further item is not this task's work — remembered, so no intake links them again;
 * - [duplicateOf]: this task is another's work — its items move to that task and it goes, while nothing was done on it.
 */
@Service
class TaskLinkActionsService(
    private val tasks: DeliveryTaskRepository,
    private val links: TaskLinkRepository,
    private val rejections: TaskLinkRejectionRepository,
    private val taskLinkerService: TaskLinkerService,
    private val gitHub: GitHubClient,
    private val jira: JiraClient,
    // Lazy: DeliveryService sits upstream of much of what this touches; all that is needed of it is the card and the delete.
    @Lazy private val deliveryService: DeliveryService,
    private val taskLog: TaskLog,
    private val portalLinks: PortalLinks,
    private val intakeLock: IntakeLock,
    private val settings: DeliverySettingsResolver,
    transactionManager: PlatformTransactionManager,
    /** How the task's people are told. Null only in tests that build this by hand: nobody is. */
    private val notifierService: NotifierService? = null,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Links [item] — a GitHub issue (`org/repo#123` or its address) or a Jira issue key — to task [id] as a further item of
     * its work, by [by]. The item must exist (a GitHub issue is read first), be no other task's, and not be a Jira task of
     * its own — that one is folded in with Duplicate of… on its card. A person's link outweighs an earlier "different work".
     */
    fun link(
        id: UUID,
        item: String,
        by: String,
    ): DeliveryTaskResponse =
        intakeLock.forProject {
            val task = find(id)
            val text = item.trim()
            val ref = GitHubIssueRef.parse(text)
            val provider: LinkProvider
            val externalId: String
            if (ref != null) {
                val org = GitHubOrgName.require(settings)
                require(ref.org.equals(org, ignoreCase = true)) { "$ref is outside the project's GitHub organization $org" }
                provider = LinkProvider.GITHUB
                externalId = ref.toString()
            } else {
                val key = text.uppercase()
                require(JIRA_KEY.matches(key)) { "Name a GitHub issue (org/repo#123, or its address) or a Jira issue key (ACME-38)" }
                require(!(task.inJira && task.issueKey == key)) { "$key is this task's own issue" }
                val jiraProject =
                    runCatching { settings.jiraProjectKey() }.getOrNull()
                        ?: throw IllegalArgumentException("The project has no Jira project to link $key from")
                require(key.substringBeforeLast('-') == jiraProject.uppercase()) { "$key is not an issue of the project's Jira project $jiraProject" }
                require(tasks.findByIssueKey(key)?.inJira != true) { "$key is a task of its own: open it and use Duplicate of… there" }
                provider = LinkProvider.JIRA
                externalId = key
            }
            links.findByProviderAndExternalId(provider, externalId)?.let { existing ->
                val owner = tasks.findById(existing.taskId).orElse(null)?.issueKey ?: "another task"
                throw IllegalStateException("$externalId is linked to $owner already")
            }
            // The item must exist where it is said to: a link to nothing would be told and moved for nothing.
            val url =
                if (ref != null) {
                    val issue =
                        TaskGitHubIdentityService.asPortal { gitHub.getIssue(ref.org, ref.repo, ref.number) }
                            ?: throw IllegalArgumentException("GitHub has no issue $ref the portal can read")
                    issue.htmlUrl
                } else {
                    require(runCatching { jira.getIssue(externalId) }.isSuccess) { "Jira has no issue $externalId the portal can read" }
                    runCatching { "${jira.browseBaseUrl().trimEnd('/')}/$externalId" }.getOrNull()
                }
            transaction.executeWithoutResult {
                rejections.deleteByTaskIdAndProviderAndExternalId(id, provider, externalId)
                taskLinkerService.link(task, provider, externalId, url, by)
            }
            taskLog.append(task, "\n--- $externalId linked to this task by $by ---\n")
            deliveryService.getById(id)
        }

    /**
     * Unlinks further item [linkId] from task [id], by [by], and remembers they are different work: no intake links them
     * again, and the item becomes a task of its own when an intake takes it. The item a task was made from stays.
     */
    fun unlink(
        id: UUID,
        linkId: UUID,
        by: String,
    ): DeliveryTaskResponse {
        val task = find(id)
        val link = links.findById(linkId).orElse(null)?.takeIf { it.taskId == id } ?: throw NotFoundException("No such link on ${task.issueKey}")
        require(!link.primary) { "${link.externalId} is the issue ${task.issueKey} was made from: it stays" }
        transaction.executeWithoutResult {
            links.delete(link)
            rejections.save(TaskLinkRejection(taskId = id, provider = link.provider, externalId = link.externalId, rejectedBy = by))
        }
        taskLog.append(task, "\n--- ${link.externalId} unlinked by $by: different work, never linked to this task again ---\n")
        return deliveryService.getById(id)
    }

    /**
     * Task [id] is task [key]'s work, says [by]: while nothing was done on it — its first phase never started, no branch,
     * no pull request — its items move to [key] as further ones (a Jira task's own issue among them), and it is deleted. The
     * GitHub issues it was linked to hear where the work goes on.
     */
    fun duplicateOf(
        id: UUID,
        key: String,
        by: String,
    ): DeliveryTaskResponse =
        intakeLock.forProject {
            val task = find(id)
            val target = tasks.findByIssueKey(key.trim().uppercase()) ?: throw NotFoundException("No task ${key.trim()} in this project")
            require(target.id != task.id) { "A task is no duplicate of itself" }
            require(target.phase != DeliveryPhase.DONE) { "${target.issueKey} is done: new work needs a task of its own" }
            check(untouched(task)) { "Work has started on ${task.issueKey}: only a task nothing was done on yet can be folded into another" }
            val moved = links.findByTaskIdOrderByCreatedAtAsc(id)
            transaction.executeWithoutResult {
                for (link in moved) {
                    // A person once unlinked this item from the target; folding it back in says otherwise.
                    rejections.deleteByTaskIdAndProviderAndExternalId(target.id!!, link.provider, link.externalId)
                    link.taskId = target.id!!
                    link.primary = false
                    links.save(link)
                }
                if (task.inJira) {
                    rejections.deleteByTaskIdAndProviderAndExternalId(target.id!!, LinkProvider.JIRA, task.issueKey)
                    val url = runCatching { "${jira.browseBaseUrl().trimEnd('/')}/${task.issueKey}" }.getOrNull()
                    taskLinkerService.link(target, LinkProvider.JIRA, task.issueKey, url, by)
                }
                deliveryService.delete(id)
            }
            val names = moved.map { it.externalId } + listOfNotNull(task.issueKey.takeIf { task.inJira })
            taskLog.append(
                target,
                "\n--- ${task.issueKey} folded into this task by $by${if (names.isEmpty()) "" else ": ${names.joinToString(", ")} linked"} ---\n",
            )
            for (link in moved.filter { it.provider == LinkProvider.GITHUB }) {
                notifierService?.notify(
                    NotificationEvent(
                        EventType.TASK_FOLDED,
                        target,
                        mapOf("foldedKey" to task.issueKey),
                        subject = IssueRef(LinkProvider.GITHUB, link.externalId),
                    ),
                )
            }
            deliveryService.getById(target.id!!)
        }

    private fun find(id: UUID): DeliveryTask = tasks.findById(id).orElseThrow { NotFoundException("Delivery task not found: $id") }

    /** Nothing was done on [task]: its first phase is still waiting to start, and no repository has its branch or a PR. */
    private fun untouched(task: DeliveryTask): Boolean =
        task.phase == task.phasesList().firstOrNull() &&
            task.phaseStatus == PhaseStatus.PENDING &&
            task.repoTargets.none { it.branchCreated || it.prUrl != null }

    companion object {
        /** A Jira issue key: a project key, a dash, a number. */
        private val JIRA_KEY = Regex("""^[A-Z][A-Z0-9_]+-\d+$""")
    }
}
