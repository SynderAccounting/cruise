package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.ProjectDocumentsCleanup
import com.synder.cruise.security.dto.ProjectDirectoryOutcome
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a deleted project leaves behind, removed off the request In the request its
 * directory is moved aside to a tombstone, `{base}/.projects/.deleted-{storage key}-{epoch millis}` ([moveAside]) — a rename,
 * at once — so a project made again with the same key gets a directory of its own; its S3 documents are listed there too. One
 * background thread ([start]), carrying the request's tenant, then deletes the tombstone and exactly the keys listed, and
 * writes one row in the platform's log with how it went. A tombstone a restart left behind is deleted at the next startup
 * ([sweepAtStartup]). Paths, buckets and folders go to the server's log only.
 */
@Component
class ProjectCleanup(
    private val audit: AuditLogRepository,
    private val lookup: SettingsLookup,
) {
    private val mapper = ObjectMapper()

    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { work -> Thread(work, "project-cleanup").apply { isDaemon = true } }

    /**
     * Moves deleted project [storageKey]'s [directory] aside — renamed, never copied — so its removal can take its time: where
     * it went, or why it did not. A [directory] of null is not the project's own ([ProjectDeletionService.projectDirectory]): left alone.
     */
    fun moveAside(
        directory: Path?,
        storageKey: String,
    ): MovedAside =
        try {
            when {
                directory == null -> {
                    logger.warn { "The directory of deleted project $storageKey is not one of its own: left where it is" }
                    MovedAside(ProjectDirectoryOutcome.FAILED, null)
                }
                !Files.exists(directory, LinkOption.NOFOLLOW_LINKS) -> MovedAside(ProjectDirectoryOutcome.MISSING, null)
                else -> {
                    val tombstone = directory.resolveSibling("$TOMBSTONE_PREFIX$storageKey-${System.currentTimeMillis()}")
                    Files.move(directory, tombstone, StandardCopyOption.ATOMIC_MOVE)
                    logger.info { "Moved the directory of deleted project $storageKey aside: $directory → $tombstone" }
                    MovedAside(ProjectDirectoryOutcome.MOVED_ASIDE, tombstone)
                }
            }
        } catch (e: Exception) {
            logger.warn(e) { "Could not move the directory of deleted project $storageKey aside ($directory): ${e.message}" }
            MovedAside(ProjectDirectoryOutcome.FAILED, null)
        }

    /**
     * Runs [job] on the cleanup thread, as the tenant this thread runs as — nobody, for a platform admin's request. Never
     * throws: the delete has committed; a job refused while the application stops leaves a tombstone the next startup removes.
     */
    fun start(job: Job) {
        try {
            execute { run(job) }
        } catch (e: RejectedExecutionException) {
            logger.warn(e) { "Cleanup of deleted project ${job.key} (${job.projectId}) not started: the application is stopping" }
        }
    }

    /** [work] on the cleanup thread, after whatever it was given before; carries this thread's tenant. */
    internal fun execute(work: () -> Unit) = executor.execute(TenantContext.wrap { work() })

    /** Deletes what [job] names, then writes its one row in the platform's log. Never throws: what fails is logged. */
    internal fun run(job: Job) {
        try {
            val directoryRemoved = job.tombstone?.let(::removeTree)
            val documents = job.documents?.takeIf { job.keys != null }
            val deletion = documents?.delete(job.keys.orEmpty())
            val directoryText =
                when {
                    directoryRemoved == true -> "directory removed"
                    directoryRemoved == null && job.directory == ProjectDirectoryOutcome.MISSING -> "there was no directory"
                    else -> "directory not removed"
                }
            val documentsText =
                when {
                    job.keys != null && deletion != null -> "${deletion.deleted} of ${job.keys.size} documents deleted"
                    job.documentsProblem != null -> "documents in S3 not listed"
                    else -> "no S3 store"
                }
            val complete = directoryText != "directory not removed" && job.documentsProblem == null && (deletion?.failed ?: 0) == 0
            val summary = "Cleanup of project ${job.name} (${job.key}) finished: $directoryText; $documentsText"
            audit.save(
                AuditLog(
                    username = job.by,
                    action = CLEANUP_ACTION,
                    module = "platform",
                    targetEntity = AuditNote.ORGANIZATION,
                    targetId = job.orgId.toString(),
                    outcome = if (complete) AuditOutcome.SUCCESS else AuditOutcome.FAILURE,
                    details = mapper.writeValueAsString(mapOf("summary" to summary, "warnings" to emptyList<String>())),
                ),
            )
            logger.info { summary }
        } catch (e: Exception) {
            logger.error(e) { "Cleanup of deleted project ${job.key} (${job.projectId}) failed: ${e.message}" }
        }
    }

    /**
     * Tombstones a restart left behind, deleted once the application is up — on the cleanup thread, not holding startup. A
     * failure is logged: it never stops the application.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun sweepAtStartup() {
        try {
            val base =
                lookup.effective(DeliverySettingKeys.REPOS_BASE_PATH)?.value?.takeIf { it.isNotBlank() } ?: ProjectDeletionService.DEFAULT_REPOS_BASE
            execute { sweep(Path.of(base, DeliverySettingsResolver.PROJECTS_DIR)) }
        } catch (e: Exception) {
            logger.warn(e) { "Startup: leftover deleted project directories not swept: ${e.message}" }
        }
    }

    /** Deletes every tombstone in [projectsDir]; how many went. A live project's directory is never one. Never throws. */
    internal fun sweep(projectsDir: Path): Int {
        if (!Files.isDirectory(projectsDir, LinkOption.NOFOLLOW_LINKS)) return 0
        val tombstones =
            try {
                Files.list(projectsDir).use { entries -> entries.filter { it.fileName.toString().startsWith(TOMBSTONE_PREFIX) }.toList() }
            } catch (e: IOException) {
                logger.warn(e) { "Startup: could not list $projectsDir for leftover deleted project directories" }
                return 0
            }
        val removed = tombstones.count(::removeTree)
        if (tombstones.isNotEmpty()) {
            logger.info {
                "Startup: deleted $removed of ${tombstones.size} leftover deleted project directories in $projectsDir"
            }
        }
        return removed
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
    }

    /** Deletes [root] and everything in it; whether it is gone. */
    private fun removeTree(root: Path): Boolean =
        try {
            deleteTree(root)
            true
        } catch (e: Exception) {
            logger.warn(e) { "Could not delete $root: ${e.message}" }
            false
        }

    /** Where a deleted project's directory went in the request ([moveAside]): its [outcome], and the tombstone when it moved. */
    data class MovedAside(
        val outcome: ProjectDirectoryOutcome,
        val tombstone: Path?,
    )

    /**
     * What is left of deleted project [key] ([name], [projectId]) of organization [orgId], deleted by [by]: its directory's
     * [tombstone] (and what became of it, [directory]), and its [documents] with the [keys] listed in the request — null when it
     * has no S3 store, or when they could not be listed ([documentsProblem]).
     */
    class Job(
        val orgId: UUID,
        val projectId: UUID,
        val key: String,
        val name: String,
        val by: String,
        val directory: ProjectDirectoryOutcome,
        val tombstone: Path?,
        val documents: ProjectDocumentsCleanup.ProjectDocuments?,
        val keys: List<String>?,
        val documentsProblem: String?,
    )

    companion object {
        /** The platform log's action of a cleanup that finished. */
        const val CLEANUP_ACTION = "delete-project-cleanup"

        /** What a moved-aside directory's name starts with: no storage key starts with a dot (`ck_projects_storage_key`). */
        const val TOMBSTONE_PREFIX = ".deleted-"

        /** Deletes [root] and everything in it, never following a symbolic link: a link is deleted as itself. */
        internal fun deleteTree(root: Path) {
            Files.walkFileTree(
                root,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: Path,
                        exc: IOException?,
                    ): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }
}
