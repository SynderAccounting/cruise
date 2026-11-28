package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.LinkState
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssueRef
import java.time.Instant
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What a task's end does to the GitHub issues linked to it — the one it was made from, and any further one: each still open is
 * closed, under the portal's GitHub identity. Telling people about the end is the notifier's
 * ([com.synder.cruise.notifications.service.NotifierService]). A refusal is a line in the task's log, never a failed step.
 */
@Service
class TaskNoticesService(
    private val links: TaskLinkRepository,
    private val gitHub: GitHubClient,
    private val taskLog: TaskLog,
) {
    fun closeIssues(task: DeliveryTask) {
        val id = task.id ?: return
        for (link in links.findByTaskIdOrderByCreatedAtAsc(id).filter { it.provider == LinkProvider.GITHUB && it.state == LinkState.OPEN }) {
            val ref = GitHubIssueRef.parse(link.externalId) ?: continue
            try {
                TaskGitHubIdentityService.asPortal { gitHub.closeIssue(ref.org, ref.repo, ref.number) }
                link.state = LinkState.CLOSED
                link.stateCheckedAt = Instant.now()
                links.save(link)
            } catch (e: Exception) {
                logger.warn { "Could not close ${link.externalId} of ${task.issueKey}: ${e.message}" }
                taskLog.append(task, "\n--- Could not close ${link.externalId}: ${e.message} ---\n")
            }
        }
    }
}
