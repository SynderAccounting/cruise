package com.synder.cruise.delivery.github

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssue
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.integration.github.GitHubReviewComment
import org.springframework.stereotype.Component

/**
 * A GitHub task's issue as its phases and its source snapshot read it: live, under the portal's GitHub identity
 * — a read leaves nothing to attribute, so it never rides a task owner's token.
 */
@Component
class GitHubTaskIssue(
    private val links: TaskLinkRepository,
    private val tasks: DeliveryTaskRepository,
    private val gitHub: GitHubClient,
) {
    /**
     * What was read: the issue and the comments of the repository's people, or [problem] — why there is nothing.
     * [leftOut] counts the comments of anyone else, which are never given to an agent: on a public repository anyone may
     * comment on an issue once it is taken, and what they write must not steer an agent that holds a write token.
     */
    data class Read(
        val ref: GitHubIssueRef?,
        val url: String?,
        val issue: GitHubIssue?,
        val comments: List<GitHubReviewComment>,
        val problem: String?,
        val leftOut: Int = 0,
    )

    /** The issue [task] reports to — its primary link; null when it has none. */
    fun refOf(task: DeliveryTask): GitHubIssueRef? = primaryLink(task)?.let { GitHubIssueRef.parse(it.externalId) }

    /** Every GitHub issue linked to [task], `org/repo#123`, oldest first — what its pull requests close. */
    fun issuesOf(task: DeliveryTask): List<String> {
        val id = task.id ?: tasks.findByIssueKey(task.issueKey)?.id ?: return emptyList()
        return links.findByTaskIdOrderByCreatedAtAsc(id).filter { it.provider == LinkProvider.GITHUB }.map { it.externalId }
    }

    fun read(task: DeliveryTask): Read {
        val link = primaryLink(task)
        val ref = link?.let { GitHubIssueRef.parse(it.externalId) } ?: return Read(null, null, null, emptyList(), "the task names no GitHub issue")
        return try {
            TaskGitHubIdentityService.asPortal {
                val issue = gitHub.getIssue(ref.org, ref.repo, ref.number)
                if (issue == null) {
                    Read(ref, link.url, null, emptyList(), "GitHub has no issue $ref any more")
                } else {
                    val (people, others) =
                        gitHub.issueComments(ref.org, ref.repo, ref.number).partition {
                            it.authorAssociation?.uppercase() in
                                INSIDERS
                        }
                    Read(ref, link.url ?: issue.htmlUrl, issue, people, null, others.size)
                }
            }
        } catch (e: Exception) {
            Read(ref, link.url, null, emptyList(), "GitHub issue $ref could not be read: ${e.message}")
        }
    }

    companion object {
        /** Whose comments a GitHub task's phases read: the repository's owner, its organization's members, its collaborators. */
        private val INSIDERS = setOf("OWNER", "MEMBER", "COLLABORATOR")
    }

    /** [task]'s primary link — found by its key when [task] is a copy with no id, as the Prompts page's preview reads one. */
    private fun primaryLink(task: DeliveryTask) = (task.id ?: tasks.findByIssueKey(task.issueKey)?.id)?.let { links.findByTaskIdAndPrimaryTrue(it) }
}
