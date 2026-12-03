package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Whose GitHub account a task's work may run under, in the order asked: who claimed it, who created it, Jira's assignee —
 * each an address, trimmed. Its owner is the first of them who still reaches the task's project
 * ([TaskGitHubIdentityService.ownerOf]).
 */
internal fun ownerCandidates(task: DeliveryTask): List<String> =
    listOfNotNull(task.operatorEmail, task.startedBy, task.assigneeEmail)
        .map { it.trim() }
        .filter { it.contains('@') }

/**
 * The GitHub owners of a list of tasks, each as [TaskGitHubIdentityService.ownersOf] answers it for one card, in two
 * statements per project however many tasks: which of the candidates reach the project, and which of the owners saved a
 * GitHub token for it. A failed read is logged and answered as no owner, so the list never fails over it.
 */
@Component
class TaskOwnersReader(
    private val orgMemberRepository: OrgMemberRepository,
    private val userProjectTokenRepository: UserProjectTokenRepository,
    /** Where a person's token may go ([PersonalTokenHosts]); null only in tests. */
    private val personalTokenHosts: PersonalTokenHosts? = null,
) {
    /** Each of [tasks]' owners by the task's id; a task missing from the answer has none. */
    fun ownersOf(tasks: List<DeliveryTask>): Map<UUID, GitHubOwners> =
        tasks
            .filter { it.id != null }
            .groupBy { it.projectId }
            .flatMap { (projectId, ofProject) ->
                try {
                    ownersIn(projectId, ofProject).toList()
                } catch (e: Exception) {
                    logger.warn(e) { "Could not look up the GitHub owners of ${ofProject.size} task(s): ${e.message}" }
                    emptyList()
                }
            }.toMap()

    private fun ownersIn(
        projectId: UUID?,
        tasks: List<DeliveryTask>,
    ): Map<UUID, GitHubOwners> {
        val candidates = tasks.associate { it.id!! to ownerCandidates(it) }
        // A task with no project yet asks for no one's reach, as its card alone does.
        val reaching = projectId?.let { reachingOf(candidates.values.flatten(), it) }
        val owners = candidates.mapValues { (_, emails) -> emails.firstOrNull { reaching == null || it.lowercase() in reaching } }
        val withToken = tokenHolders(owners.values.filterNotNull().distinct(), projectId)
        return owners.mapValues { (_, owner) -> GitHubOwners(owner, owner?.takeIf { it in withToken }) }
    }

    /** Of [emails], those who reach project [projectId], lowercase. */
    private fun reachingOf(
        emails: List<String>,
        projectId: UUID,
    ): Set<String> {
        val asked = emails.map { it.lowercase() }.distinct()
        return if (asked.isEmpty()) emptySet() else orgMemberRepository.reachingProject(asked, projectId).toSet()
    }

    /** Of [owners], those whose own token the work runs under: saved for project [projectId], and its hosts allowed. */
    private fun tokenHolders(
        owners: List<String>,
        projectId: UUID?,
    ): Set<String> {
        if (projectId == null || owners.isEmpty()) return emptySet()
        if (runCatching { personalTokenHosts?.refusalFor(projectId) }.getOrNull() != null) return emptySet()
        return runCatching { userProjectTokenRepository.emailsWithToken(owners, projectId).toSet() }
            .onFailure { logger.warn { "Could not read who saved a GitHub token for project $projectId: ${it.message}" } }
            .getOrDefault(emptySet())
    }
}
