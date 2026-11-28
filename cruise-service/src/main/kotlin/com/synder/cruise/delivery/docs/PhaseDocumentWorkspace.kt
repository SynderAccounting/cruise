package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The one place that knows both a working copy and the store.
 *
 * [stage] puts the documents an agent is told to read into its worktree before the session; [harvest]
 * takes what the session wrote back out. With the branch not a storage target, a document is never committed
 * between the two: the caller has already added `docs/{issueKey}/` to the clone's `.git/info/exclude`, and git
 * ignore rules apply only to untracked files, so a staged document is invisible to `git add -A` and survives
 * `git clean -fd`. With the branch a target, the caller lifts that exclusion instead and the documents ride it too.
 *
 * [harvest] is a no-op when no store is selected, which leaves the branch as the only home of a local session's
 * documents. [stage] also reads the portal's own copy ([PhaseDocumentStore.saveOwnCopy]): a local phase that follows an
 * external one finds the external agent's document there even with no store selected.
 */
@Component
class PhaseDocumentWorkspace(
    private val store: PhaseDocumentStore,
    private val gitExecutor: GitExecutor,
) {
    fun enabled(): Boolean = store.enabled()

    /**
     * Uploads the phase documents present in [docsDir]; returns how many. Only the names in
     * [PhaseDocuments] are stored: a markdown file an agent invented beyond the contract is not shown
     * by the Documents tab either, and that map is where the two ends agree. [docsDir] is `docs/{key}` of a working
     * copy, whose files a session wrote: each is read only as a regular file of that working copy ([AgentFiles]).
     */
    fun harvest(
        issueKey: String,
        repo: String,
        docsDir: File,
    ): Int {
        if (!store.enabled() || !AgentFiles.isDirectory(docsDir)) return 0
        val workingCopy = workingCopyOf(docsDir)
        var stored = 0
        for (fileName in PhaseDocuments.byPhase.values.distinct()) {
            val text = AgentFiles.readText(File(docsDir, fileName), workingCopy) ?: continue
            store.save(issueKey, repo, fileName, text)
            stored++
        }
        if (stored > 0) logger.info { "docs: harvested $stored document(s) for $issueKey ($repo)" }
        return stored
    }

    /**
     * Writes every stored document into [docsDir]; returns how many. A document git already TRACKS in
     * this working copy is left alone: on a branch from a task that predates the store the documents
     * are committed, so a staged copy would show up as a modification and could be swept into the
     * agent's own `git add -A`. The branch's copy is what the readers would return anyway.
     *
     * Then what only a store Settings no longer selects holds ([PhaseDocumentStore.retired]) — read last, as every
     * reader does: never over a copy the working copy already has, which a session wrote since the switch.
     */
    fun stage(
        issueKey: String,
        repo: String,
        docsDir: File,
    ): Int {
        val names = store.list(issueKey, repo)
        val retired = store.retired()
        val retiredNames = retired?.let { runCatching { it.list(issueKey, repo) }.getOrDefault(emptyList()) }.orEmpty() - names.toSet()
        if (names.isEmpty() && retiredNames.isEmpty()) return 0
        val workingCopy = workingCopyOf(docsDir)
        AgentFiles.ensureDir(docsDir, workingCopy)
        var staged = 0
        for (fileName in names) {
            if (isTracked(docsDir, fileName)) {
                logger.info { "docs: $issueKey/$repo/$fileName is tracked on the branch — left as it is" }
                continue
            }
            val content = store.read(issueKey, repo, fileName) ?: continue
            AgentFiles.writeText(File(docsDir, fileName), workingCopy, content)
            staged++
        }
        for (fileName in retiredNames) {
            if (File(docsDir, fileName).exists() || isTracked(docsDir, fileName)) continue
            val content = runCatching { retired?.read(issueKey, repo, fileName) }.getOrNull() ?: continue
            AgentFiles.writeText(File(docsDir, fileName), workingCopy, content)
            staged++
        }
        logger.info { "docs: staged $staged document(s) for $issueKey ($repo) into $docsDir" }
        return staged
    }

    /** The working copy `docs/{key}` [docsDir] is in: the root no read or write of a document may leave. */
    private fun workingCopyOf(docsDir: File): File = docsDir.absoluteFile.parentFile.parentFile

    /** True when git already tracks [fileName] in [docsDir] — paths are resolved against the directory. */
    private fun isTracked(
        docsDir: File,
        fileName: String,
    ): Boolean {
        if (!docsDir.isDirectory) return false
        return gitExecutor.run(docsDir, listOf("ls-files", "--error-unmatch", "--", fileName)).ok
    }
}
