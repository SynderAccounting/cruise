package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * A task's phase documents, from wherever they are — the one answer to "what did the earlier phases write" that the
 * external work order, IMPLEMENT's handoff, a Full rework and a start-over's finish all need.
 *
 * In order: the store (the portal's own copy included — see [PhaseDocumentStore.saveOwnCopy]), then the working copy a
 * local session left them in, then — only for what neither has — the branch on GitHub, and after it a store Settings no
 * longer selects ([PhaseDocumentStore.retired]). The branch is asked per file: it is a network round trip each, and for
 * most tasks the first two answer everything.
 */
@Component
class PhaseDocumentReader(
    private val store: PhaseDocumentStore,
    private val workspaceManager: SessionWorkspaceManager,
    private val gitHubClient: GitHubClient,
    private val settings: DeliverySettingsResolver,
) {
    /** The documents of [names] that [issueKey] has for [repo], in the order asked; a document found nowhere is left out. */
    fun read(
        issueKey: String,
        repo: String,
        branch: String,
        names: Collection<String>,
    ): Map<String, String> {
        if (names.isEmpty()) return emptyMap()
        val found = mutableMapOf<String, String>()
        val stored =
            try {
                store.list(issueKey, repo).toSet()
            } catch (e: Exception) {
                logger.warn { "docs: could not list $issueKey/$repo in the store: ${e.message}" }
                emptySet()
            }
        for (name in names.filter { it in stored }) {
            try {
                store.read(issueKey, repo, name)?.let { found[name] = it }
            } catch (e: Exception) {
                logger.warn { "docs: could not read $issueKey/$repo/$name from the store: ${e.message}" }
            }
        }
        val workingCopy = workspaceManager.sessionDir(repo, branch)
        val docsDir = File(workingCopy, "docs/$issueKey")
        for (name in names.filterNot { it in found }) {
            // A file of the working copy's, never a link out of it (AgentFiles): a session writes there.
            AgentFiles.readText(File(docsDir, name), workingCopy)?.let { found[name] = it }
        }
        val missing = names.filterNot { it in found }
        // With no GitHub organization set there is no branch to read: fall through to what the store no longer
        // selected may still have, like DeliveryService.documentsFor degrades for the Documents tab.
        val org = if (missing.isNotEmpty()) GitHubOrgName.of(settings) else null
        if (org != null) {
            for (name in missing) {
                try {
                    TaskGitHubIdentityService
                        .asPortal { gitHubClient.findFileContent(org, repo, "docs/$issueKey/$name", branch) }
                        ?.let { found[name] = it }
                } catch (e: Exception) {
                    logger.warn { "docs: could not read docs/$issueKey/$name from $repo@$branch: ${e.message}" }
                }
            }
        }
        val retired = store.retired()
        if (retired != null) {
            for (name in names.filterNot { it in found }) {
                try {
                    retired.read(issueKey, repo, name)?.let { found[name] = it }
                } catch (e: Exception) {
                    logger.warn { "docs: could not read $issueKey/$repo/$name from the store no longer selected: ${e.message}" }
                }
            }
        }
        return names.mapNotNull { name -> found[name]?.let { name to it } }.toMap()
    }
}
