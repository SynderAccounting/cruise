package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * Puts an external agent's document everywhere the portal keeps phase documents. The agent sends text and never
 * commits a document itself; the portal does, according to where the work stands:
 * - [write], for analysis phases: into the store (the portal's own copy when none is selected), **never committed**:
 *   the branch does not exist yet and IMPLEMENT's handoff creates it with these documents on it.
 * - [writeOnPushedBranch], for IMPLEMENT and its review rounds: **one commit straight onto the branch on GitHub**,
 *   since the agent already pushed and the portal's working copy is behind it.
 * - [ensureOnBranch], after an agent started a repository over: earlier phases' documents put back on the branch.
 */
@Component
class AgentDocumentWriter(
    private val settings: DeliverySettingsResolver,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val documentStore: PhaseDocumentStore,
    private val storageTargets: DocumentStorageTargets,
    private val gitHubClient: GitHubClient,
) {
    /**
     * Keeps an analysis phase's [documents] in the store, returning the ones that landed. A document naming a
     * repository outside the run's scope is refused before anything is written (a half-applied result is worse). A
     * later write failure is logged and skipped: the phase is over either way and the response says what made it.
     */
    fun write(
        task: DeliveryTask,
        phase: DeliveryPhase,
        documents: List<AgentDocument>,
    ): List<WrittenDocument> {
        val primaryRepo = PrimaryRepo.orderOf(settings)
        return resolve(task.scopedTargets(primaryRepo), documents).mapNotNull { (target, doc) -> keep(task, phase, target.repo, doc) }
    }

    /**
     * Files the document of work already on origin (`implement.md`, a review round's `review.md`), committing the
     * branch's copy on GitHub when the branch is a target. [targets] is the run's own scope. Refusals and failures
     * are [write]'s.
     */
    fun writeOnPushedBranch(
        task: DeliveryTask,
        phase: DeliveryPhase,
        targets: List<DeliveryRepoTarget>,
        documents: List<AgentDocument>,
    ): List<WrittenDocument> {
        val resolved = resolve(targets, documents)
        return file(task, phase, resolved) { target, doc -> commitOnGitHub(task, phase, target, doc) }
    }

    /** [write]'s refusal on its own, for a caller with side effects (a Jira comment, a recorded PR) to run first. */
    fun requireInScope(
        targets: List<DeliveryRepoTarget>,
        documents: List<AgentDocument>,
    ) {
        resolve(targets, documents)
    }

    private fun resolve(
        targets: List<DeliveryRepoTarget>,
        documents: List<AgentDocument>,
    ): List<Pair<DeliveryRepoTarget, AgentDocument>> =
        documents.map { doc ->
            val repo =
                doc.repo
                    ?.trim()
                    .orEmpty()
                    .ifEmpty { targets.firstOrNull()?.repo.orEmpty() }
            val target =
                targets.find { it.repo.equals(repo, ignoreCase = true) }
                    ?: throw ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "\"$repo\" is not a repository of this work order — expected one of " +
                            targets.joinToString(", ") { it.repo },
                    )
            target to doc
        }

    private fun file(
        task: DeliveryTask,
        phase: DeliveryPhase,
        resolved: List<Pair<DeliveryRepoTarget, AgentDocument>>,
        commitOne: (DeliveryRepoTarget, AgentDocument) -> WrittenDocument?,
    ): List<WrittenDocument> {
        // Every selected target gets a copy: two independent legs. The store needs no commit or identity.
        val stored =
            if (documentStore.enabled()) {
                resolved.mapNotNull { (target, doc) -> fileOne(task, phase, target.repo, doc) }
            } else {
                emptyList()
            }
        if (!storageTargets.git()) return stored
        // One identity for the whole batch, the owner's: these commits ride into the task's pull request, so author and
        // committer must match.
        val committed =
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                resolved.mapNotNull { (target, doc) -> commitOne(target, doc) }
            }
        return (stored + committed).distinct()
    }

    /** The store path. A failure is logged and skipped, like every document write. */
    private fun fileOne(
        task: DeliveryTask,
        phase: DeliveryPhase,
        repo: String,
        doc: AgentDocument,
    ): WrittenDocument? {
        val filename = safeName(doc.filename, phase)
        return try {
            documentStore.save(task.issueKey, repo, filename, doc.content)
            logger.info { "agent-docs: stored docs/${task.issueKey}/$filename for $repo" }
            WrittenDocument(repo, filename)
        } catch (e: Exception) {
            logger.warn { "agent-docs: could not store $filename in $repo for ${task.issueKey}: ${e.message}" }
            null
        }
    }

    private fun keep(
        task: DeliveryTask,
        phase: DeliveryPhase,
        repo: String,
        doc: AgentDocument,
    ): WrittenDocument? {
        val filename = safeName(doc.filename, phase)
        return try {
            documentStore.saveOwnCopy(task.issueKey, repo, filename, doc.content)
            logger.info { "agent-docs: kept docs/${task.issueKey}/$filename for $repo" }
            WrittenDocument(repo, filename)
        } catch (e: Exception) {
            logger.warn { "agent-docs: could not keep $filename in $repo for ${task.issueKey}: ${e.message}" }
            null
        }
    }

    /**
     * Makes the branch carry [keep] and not [remove] under `docs/{issueKey}/`, after an agent's start-over reset took
     * earlier documents off it. A document the branch already has word for word is left alone. Only when the branch
     * is a storage target. Returns what changed, a removed document prefixed with `-`.
     */
    fun ensureOnBranch(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        keep: Map<String, String>,
        remove: Collection<String>,
    ): List<String> {
        if (!storageTargets.git()) return emptyList()
        val org = GitHubOrgName.require(settings)
        val changed = mutableListOf<String>()
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            keep.forEach { (name, content) ->
                val path = "docs/${task.issueKey}/$name"
                try {
                    val onBranch = TaskGitHubIdentityService.asPortal { gitHubClient.findFileContent(org, target.repo, path, target.branch) }
                    if (onBranch != content) {
                        gitHubClient.putFileContent(
                            org,
                            target.repo,
                            path,
                            target.branch,
                            content,
                            "${task.issueKey}: restore $name after a full rework",
                        )
                        changed += name
                    }
                } catch (e: Exception) {
                    logger.warn { "agent-docs: could not restore $path on ${target.repo}@${target.branch}: ${e.message}" }
                }
            }
            remove.forEach { name ->
                val path = "docs/${task.issueKey}/$name"
                try {
                    if (gitHubClient.deleteFileContent(
                            org,
                            target.repo,
                            path,
                            target.branch,
                            "${task.issueKey}: drop $name of the discarded attempt",
                        )
                    ) {
                        changed += "-$name"
                    }
                } catch (e: Exception) {
                    logger.warn { "agent-docs: could not remove $path from ${target.repo}@${target.branch}: ${e.message}" }
                }
            }
        }
        return changed
    }

    /** One commit on GitHub under the identity in force; the portal's local working copy is behind the agent's commits. */
    private fun commitOnGitHub(
        task: DeliveryTask,
        phase: DeliveryPhase,
        target: DeliveryRepoTarget,
        doc: AgentDocument,
    ): WrittenDocument? {
        val filename = safeName(doc.filename, phase)
        val path = "docs/${task.issueKey}/$filename"
        return try {
            val org = GitHubOrgName.require(settings)
            gitHubClient.putFileContent(org, target.repo, path, target.branch, doc.content, commitMessage(task, phase))
            logger.info { "agent-docs: committed $path onto ${target.repo}@${target.branch} for ${task.issueKey}" }
            WrittenDocument(target.repo, filename)
        } catch (e: Exception) {
            logger.warn { "agent-docs: could not commit $path onto ${target.repo}@${target.branch} for ${task.issueKey}: ${e.message}" }
            null
        }
    }

    /** The phase's own document name unless the agent named one, and never a path: a slash or `..` would escape `docs/{issueKey}`. */
    private fun safeName(
        requested: String?,
        phase: DeliveryPhase,
    ): String {
        val default = PhaseDocuments.of(phase) ?: "${phase.name.lowercase()}.md"
        return requested
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') && !it.contains("..") }
            ?: default
    }

    /** Same message a local session commits with, so a branch reads the same whoever ran the phase. */
    private fun commitMessage(
        task: DeliveryTask,
        phase: DeliveryPhase,
    ): String =
        if (phase == DeliveryPhase.REVIEW) {
            "${task.issueKey}: Review phase summary"
        } else {
            "${task.issueKey}: ${phase.name.lowercase().replaceFirstChar { it.uppercase() }} phase complete"
        }
}
