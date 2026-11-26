package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** Scratch dirs older than this are leftovers from a crash between download and session. */
private const val STALE_AFTER_MS = 24L * 60 * 60 * 1000

/**
 * Downloads a Jira issue's image attachments to disk so an agent can open them as files.
 *
 * Shared by the QA bug-fix flow (a bug's screenshots, per fix attempt) and by the task phases (the ticket's
 * own mock-ups). Files land OUTSIDE every repository working tree: the startup janitor runs `git clean -fd`
 * over the clones, and anything parked inside one would be swept away between phases.
 */
@Component
class JiraImageStore(
    private val jiraClient: JiraClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    /**
     * The project's directory: what no file of these downloads may lead out of. Sessions read them, and write in the same
     * tree — every read, write, listing and delete goes through [AgentFiles].
     */
    fun projectRoot(): File = File(reposBasePath)

    /** Where one download set lives: `<repos base>/<root>/<name>`. */
    fun dirFor(
        root: String,
        name: String,
    ): File = File("$reposBasePath/$root/$name")

    /**
     * Fetches [issueKey]'s image attachments into [dirFor]. Best-effort: a failure anywhere is logged and
     * reflected in the result, never thrown — a missing screenshot must not fail a phase.
     *
     * An image already on disk at the size Jira reports is kept as is, so re-running a phase (or walking the
     * next repository of a multi-repo task) does not re-download the same megabytes.
     */
    fun download(
        issueKey: String,
        root: String,
        name: String,
    ): JiraImages {
        val attachments =
            try {
                jiraClient.getImageAttachments(issueKey)
            } catch (e: Exception) {
                logger.warn { "jira-images: failed to list attachments for $issueKey: ${e.message}" }
                return JiraImages(paths = emptyList(), listed = 0, listFailed = true)
            }
        if (attachments.isEmpty()) return JiraImages(paths = emptyList(), listed = 0, listFailed = false)
        val dir = dirFor(root, name)
        val project = projectRoot()
        try {
            AgentFiles.ensureDir(dir, project)
        } catch (e: Exception) {
            logger.warn { "jira-images: no directory for $issueKey's images: ${e.message}" }
            return JiraImages(paths = emptyList(), listed = attachments.size, listFailed = false)
        }
        val paths =
            attachments.mapIndexedNotNull { i, att ->
                // Index prefix: Jira allows duplicate filenames, and it neutralizes odd ones ("", ".", "..").
                val file = File(dir, "$i-${File(att.filename).name}")
                if (AgentFiles.isFile(file, project) && file.length() == att.sizeBytes) return@mapIndexedNotNull file.absolutePath
                try {
                    val bytes = jiraClient.downloadAttachment(att.contentUrl)
                    if (bytes.isEmpty()) {
                        // A 3xx or contract drift upstream yields an empty body — never hand over a 0-byte "image".
                        logger.warn { "jira-images: empty download for ${att.filename} ($issueKey) — skipping" }
                        return@mapIndexedNotNull null
                    }
                    AgentFiles.writeBytes(file, project, bytes)
                    file.absolutePath
                } catch (e: Exception) {
                    logger.warn { "jira-images: failed to download ${att.filename} for $issueKey: ${e.message}" }
                    null
                }
            }
        return JiraImages(paths = paths, listed = attachments.size, listFailed = false)
    }

    /**
     * Everything already on disk for one issue, image attachments and Figma renders alike.
     *
     * Serving a file should not re-ask Jira for the list: the directory is the record of what was fetched,
     * and it also holds designs [FigmaDesignReader] wrote, which no Jira listing would ever mention.
     */
    fun existing(
        root: String,
        name: String,
    ): List<File> {
        val project = projectRoot()
        // Regular files of the project's own only: a link a session left here is never served.
        return AgentFiles.list(dirFor(root, name), project).filter { AgentFiles.isFile(it, project) }
    }

    /** Deletes one download set ([dirFor]) — never through a link. */
    fun delete(
        root: String,
        name: String,
    ) = AgentFiles.deleteTree(dirFor(root, name), projectRoot())

    /**
     * Deletes [root]'s subdirs untouched for a day — leftovers from a crash between download and session — never through a
     * link: a [root] that is one goes as itself, and so does an entry that is one.
     */
    fun sweepStale(root: String) {
        val cutoff = System.currentTimeMillis() - STALE_AFTER_MS
        AgentFiles.clear(File(reposBasePath, root), projectRoot()) { !AgentFiles.isDirectory(it) || AgentFiles.lastModified(it) < cutoff }
    }
}
