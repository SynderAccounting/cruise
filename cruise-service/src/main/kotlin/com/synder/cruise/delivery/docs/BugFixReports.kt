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
 * A QA bug fix's report, and where it goes: the storage targets of Settings → Files, like a phase document.
 *
 * In a working copy, and on the fix branch when the branch is a target, the report keeps the path the fix session has
 * always written: `docs/{bugKey}/fix-report.md` in each repository it fixed. In a store it is kept with the task the bug
 * belongs to — `{taskKey}/{repo}/{bugKey}/fix-report.md`, a folder below that repository's phase documents. Below, not
 * beside: [PhaseDocumentStore.list] answers with a repository's own files only, so a report is never staged into a
 * phase's working copy, and [PhaseDocumentStore.deleteAll] still takes it with the task.
 *
 * Everything here is best-effort. A report is the fix's explanation, not the fix: its pull requests are open by the time
 * it is filed, and nothing about the report may fail them.
 */
@Component
class BugFixReports(
    private val targets: DocumentStorageTargets,
    private val store: PhaseDocumentStore,
    private val workspaceManager: SessionWorkspaceManager,
    private val gitHubClient: GitHubClient,
    private val settings: DeliverySettingsResolver,
) {
    /** What [file] did: the report for the card — the first one found — and what could not be filed, one line each. */
    data class Filed(
        val report: String?,
        val problems: List<String>,
    )

    /** Whether the fix session commits its report onto the fix branch. Read once per fix: the prompt and [prepare] must agree. */
    fun committedToBranch(): Boolean = targets.git()

    /**
     * Before the session: each repository's clone excludes `docs/{bugKey}/` exactly when the report is not [committed] — so
     * the agent's `git add -A` cannot sweep it in, and an exclusion left from an earlier setting cannot refuse the commit the
     * prompt asks for. A clone that cannot be told is passed over: the worst it costs is a report a careless `git add -A`
     * commits.
     */
    fun prepare(
        bugKey: String,
        repos: List<String>,
        committed: Boolean,
    ) {
        for (repo in repos) {
            try {
                workspaceManager.excludeDocuments(repo, bugKey, excluded = !committed)
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: could not update the exclude list of $repo for $bugKey: ${e.message}" }
            }
        }
    }

    /**
     * After a session that opened pull requests: the report each of [repos] holds — its working copy, else its fix branch
     * on GitHub — filed in every selected content store under [taskKey]. A fix whose task is gone ([taskKey] null) has
     * nowhere to file it; its report is still read for the card.
     */
    fun file(
        taskKey: String?,
        bugKey: String,
        fixBranch: String,
        repos: List<String>,
    ): Filed {
        val problems = mutableListOf<String>()
        var first: String? = null
        for (repo in repos) {
            val report = read(bugKey, fixBranch, repo) ?: continue
            if (first == null) first = report
            if (taskKey == null) continue
            try {
                if (store.enabled()) store.save(taskKey, repo, storedName(bugKey), report)
            } catch (e: Exception) {
                logger.warn { "qa-bugfix: could not file the fix report of $bugKey for $repo: ${e.message}" }
                problems += "$repo: ${e.message}"
            }
        }
        return Filed(first, problems)
    }

    /**
     * The report in [repo]'s working copy of the fix, else on its fix branch; null when neither has one, and never an
     * exception. The working copy is the fix's own worktree only: with that gone, the clone it falls back to sits on the
     * base branch, where a report of the same name is an older fix's, merged long ago.
     */
    private fun read(
        bugKey: String,
        fixBranch: String,
        repo: String,
    ): String? {
        val local =
            runCatching {
                workspaceManager
                    .sessionDirOrNull(repo, fixBranch)
                    ?.let { workingCopy -> AgentFiles.readText(File(workingCopy, pathIn(bugKey)), workingCopy) }
            }.onFailure { logger.warn { "qa-bugfix: could not read ${pathIn(bugKey)} in the working copy of $repo: ${it.message}" } }
                .getOrNull()
        if (!local.isNullOrBlank()) return local
        return try {
            val org = GitHubOrgName.require(settings)
            TaskGitHubIdentityService
                .asPortal { gitHubClient.findFileContent(org, repo, pathIn(bugKey), fixBranch) }
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            logger.warn { "qa-bugfix: could not read ${pathIn(bugKey)} from $repo@$fixBranch: ${e.message}" }
            null
        }
    }

    companion object {
        const val FILE_NAME = "fix-report.md"

        /** Where a fix session writes its report in a repository's working copy — and where the branch carries it. */
        fun pathIn(bugKey: String): String = "docs/$bugKey/$FILE_NAME"

        /** The report's name in a store: a folder below the repository's phase documents. */
        fun storedName(bugKey: String): String = "$bugKey/$FILE_NAME"
    }
}
