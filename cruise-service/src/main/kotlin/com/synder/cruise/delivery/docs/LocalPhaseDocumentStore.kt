package com.synder.cruise.delivery.docs

import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * Phase documents in a directory the portal owns, laid out `{root}/{issueKey}/{repo}/{fileName}` — the same
 * shape as the S3 keys, so the two stores are interchangeable to every reader.
 *
 * The root is **outside every repository**, and that is the entire reason this target exists rather than
 * reusing the worktree copy: inside a repository, the startup janitor's `git clean -fd` and the worktree
 * teardown both delete it, which is the failure this storage work exists to end.
 *
 * The root is supplied as a lambda rather than a string because it derives from a setting that can change
 * without a restart.
 *
 * Only [read] is forgiving — a document that was never written is a normal answer, not a fault. Every other
 * failure propagates: losing a phase's product quietly is worse than a phase that stops and says why.
 */
class LocalPhaseDocumentStore(
    private val root: () -> File,
) : PhaseDocumentStore {
    override fun enabled(): Boolean = true

    override fun sourceName(): String = "disk"

    override fun save(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) {
        val file = fileFor(issueKey, repo, fileName)
        AgentFiles.writeText(file, project(), content)
        logger.info { "docs: stored ${file.path} (${content.length} chars)" }
    }

    override fun read(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String? = AgentFiles.readText(fileFor(issueKey, repo, fileName), project())

    override fun list(
        issueKey: String,
        repo: String,
    ): List<String> {
        val project = project()
        return AgentFiles
            .list(dirFor(issueKey, repo), project)
            .filter { AgentFiles.isFile(it, project) }
            .map { it.name }
            .sorted()
    }

    override fun delete(
        issueKey: String,
        repo: String,
        fileName: String,
    ) {
        AgentFiles.deleteTree(fileFor(issueKey, repo, fileName), project())
    }

    override fun deleteAll(issueKey: String) {
        val dir = File(root(), segment(issueKey))
        if (!AgentFiles.isDirectory(dir)) return
        val removed = AgentFiles.deleteTree(dir, project())
        if (removed) logger.info { "docs: deleted ${dir.path}" }
    }

    private fun dirFor(
        issueKey: String,
        repo: String,
    ): File = File(File(root(), segment(issueKey)), segment(repo))

    /**
     * The project's directory the store's root is in: no document is read, written or deleted through a link below it
     * ([AgentFiles]) — sessions write in that tree.
     */
    private fun project(): File = root().absoluteFile.parentFile

    private fun fileFor(
        issueKey: String,
        repo: String,
        fileName: String,
    ): File = File(dirFor(issueKey, repo), relativePath(fileName))

    /**
     * A document's name, or a path below the repository's folder (`ACME-2/fix-report.md` — a bug fix's report, kept apart
     * from the phase documents [list] returns). Every segment is checked like a name, so none of them leads out.
     */
    private fun relativePath(fileName: String): String = fileName.split('/').joinToString(File.separator) { segment(it) }

    /** A path segment the caller supplied: never blank, never a path, never a way out of the root. */
    private fun segment(value: String): String {
        require(value.isNotBlank()) { "A document path segment must not be blank" }
        require(!value.contains('/') && !value.contains('\\')) { "A document path segment must not contain a path: $value" }
        require(!value.contains("..")) { "A document path segment must not contain '..': $value" }
        require(value.trim() != ".") { "A document path segment must not be '.'" }
        return value.trim()
    }
}
