package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.ProjectDocumentsCleanup
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.ChatSessionRunner
import com.synder.cruise.security.dto.ProjectDeletionBlocker
import com.synder.cruise.security.dto.ProjectDeletionCounts
import com.synder.cruise.security.dto.ProjectDeletionPreview
import com.synder.cruise.security.dto.ProjectDeletionResult
import com.synder.cruise.security.dto.ProjectDirectoryOutcome
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.nio.file.Path
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A platform admin deleting an archived project for good: its row goes and the database cascades every project table, its settings rows, invitation
 * grants and credit
 * pauses; `users.last_project_id` and `audit_logs.project_id` become empty, the organization's log keeping its history.
 * Where its documents are is read before — as the project, its own S3 connection included — while its settings rows still
 * exist. Once the delete commits, its directory `{repos base}/.projects/{storage key}` is moved aside and its documents under
 * exactly `{folder}/{storage key}/` are listed, both at once; [ProjectCleanup] removes them in the background and says how
 * in the platform's log. Neither ever undoes the delete. GitHub and Jira are left alone. The project cap frees a place.
 *
 * Refused, after the organization's row is locked as an archive locks it: a project not archived (its MANAGER archives
 * it first), the root project's — whose directory is the repositories' root and whose documents share the S3 folder's root — one with
 * a session running (a task's phase, a bug fix, a chat turn), and a confirmation that is not exactly its key. It names
 * the organization and the project explicitly: the request runs as nobody, and every statement it makes is on tables no
 * tenant filters, or native with the project named.
 */
@Service
class ProjectDeletionService(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val tasks: DeliveryTaskRepository,
    private val bugFixes: DeliveryBugFixRepository,
    private val chats: ChatRepository,
    private val chatTurns: ChatSessionRunner,
    private val settings: DeliverySettingsResolver,
    private val documents: ProjectDocumentsCleanup,
    private val cleanup: ProjectCleanup,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** What deleting project [projectId] of organization [orgId] would take, and what refuses it now. */
    fun preview(
        orgId: UUID,
        projectId: UUID,
    ): ProjectDeletionPreview {
        val project = projectOf(orgId, projectId)
        return ProjectDeletionPreview(
            projectId = project.id.toString(),
            key = project.key,
            name = project.name,
            archived = project.archivedAt != null,
            counts = countsOf(projectId),
            directory = project.storageKey.ifEmpty { null }?.let { "${DeliverySettingsResolver.PROJECTS_DIR}/$it" },
            blockers = blockers(project).map { ProjectDeletionBlocker(it.code, it.message) },
        )
    }

    /**
     * Deletes project [projectId] of organization [orgId], as [by], when [confirm] is exactly its key: the row in a transaction
     * of its own; then its directory moved aside and its S3 documents listed, removed in the background. The audit note says
     * what went with it.
     */
    fun delete(
        orgId: UUID,
        projectId: UUID,
        confirm: String?,
        by: String,
    ): ProjectDeletionResult {
        // Checked again under the lock below; first here, so a refused delete reads no connection.
        val before = projectOf(orgId, projectId)
        refuseIfBlocked(before, confirm)
        // Before the delete: the project's settings rows — an S3 connection of its own among them — go with its row.
        val tenant = Tenant(before.orgId, before.id, before.storageKey)
        val (store, storeProblem) = locateDocuments(tenant)
        val directory = directoryOf(before)
        val (project, organization, counts) =
            transaction.execute {
                val organization = organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")
                val project = projectOf(orgId, projectId)
                refuseIfBlocked(project, confirm)
                val counts = countsOf(projectId)
                projects.delete(project)
                projects.flush()
                Triple(project, organization.name, counts)
            }!!
        // Its settings rows went with it: nothing read of them may stay cached.
        settings.evict()
        val moved = cleanup.moveAside(directory, project.storageKey)
        val (keys, listProblem) = store?.let { listDocuments(project, it) } ?: (null to null)
        val documentsProblem = storeProblem ?: listProblem
        cleanup.start(
            ProjectCleanup.Job(
                orgId = orgId,
                projectId = projectId,
                key = project.key,
                name = project.name,
                by = by,
                directory = moved.outcome,
                tombstone = moved.tombstone,
                documents = store,
                keys = keys,
                documentsProblem = documentsProblem,
            ),
        )
        val result =
            ProjectDeletionResult(
                projectId = projectId.toString(),
                name = project.name,
                key = project.key,
                directory = moved.outcome,
                documentsQueued = keys?.size,
                documentsProblem = documentsProblem,
                cleanupInBackground = true,
            )
        val note = "Deleted project ${project.key} (${project.name}) of $organization: ${describe(counts)}; ${outcome(result)}"
        AuditNote.set(note)
        logger.info { "$note — by $by" }
        return result
    }

    /** Refuses deleting [project] now: its first blocker, else a [confirm] that is not exactly its key. */
    private fun refuseIfBlocked(
        project: Project,
        confirm: String?,
    ) {
        blockers(project).firstOrNull()?.let { throw it }
        if (confirm != project.key) throw AdminRefusal.confirmationMismatch("the project's key, ${project.key}")
    }

    /** What refuses deleting [project] now, in the order they are checked. */
    private fun blockers(project: Project): List<AdminRefusal> {
        val turns = chatTurns.runningChats().takeIf { it.isNotEmpty() }?.let { chats.countInProject(project.id!!, it) } ?: 0
        val running = tasks.countRunningInProject(project.id!!) + bugFixes.countRunningInProject(project.id!!) + turns
        return listOfNotNull(
            AdminRefusal
                .conflict(AdminRefusal.NOT_ARCHIVED, "Only an archived project is deleted: its manager archives it first")
                .takeIf { project.archivedAt == null },
            AdminRefusal
                .conflict(
                    AdminRefusal.PROTECTED_PROJECT,
                    "${project.name}'s directory is the repositories' root, and its documents share the storage's root: it is never deleted",
                ).takeIf { project.storageKey.isEmpty() },
            AdminRefusal
                .conflict(
                    AdminRefusal.SESSIONS_RUNNING,
                    "Stop the ${if (running == 1L) "running session" else "$running running sessions"} of ${project.name} first",
                ).takeIf { running > 0 },
        )
    }

    /** Project [projectId] when it is organization [orgId]'s; another organization's is not found, as one that does not exist. */
    private fun projectOf(
        orgId: UUID,
        projectId: UUID,
    ): Project = projects.findById(projectId).orElse(null)?.takeIf { it.orgId == orgId } ?: throw NotFoundException("Project not found: $projectId")

    private fun countsOf(projectId: UUID): ProjectDeletionCounts =
        projects.contentsOf(projectId).let {
            ProjectDeletionCounts(
                tasks = it.tasks,
                bugFixes = it.bugFixes,
                repositories = it.repositories,
                agents = it.agents,
                chats = it.chats,
                snapshots = it.snapshots,
            )
        }

    /**
     * [project]'s directory as the repositories' base gives it to the project — or null unless it sits strictly under
     * `{base}/.projects/` with the storage key as its own name.
     */
    private fun directoryOf(project: Project): Path? {
        if (!STORAGE_KEY.matches(project.storageKey)) return null
        val root =
            TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) {
                settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, DEFAULT_REPOS_BASE)
            }
        return projectDirectory(root, project.storageKey)
    }

    /**
     * The document store of the project [tenant] names, read as that project — its own S3 connection when it has one — and why
     * it could not be read. Neither when it has no S3 connection. Where it is goes to the log only.
     */
    private fun locateDocuments(tenant: Tenant): Pair<ProjectDocumentsCleanup.ProjectDocuments?, String?> =
        try {
            documents.locate(tenant) to null
        } catch (e: Exception) {
            logger.warn(e) { "The S3 store of project ${tenant.storageKey} (${tenant.projectId}) could not be read: ${e.message}" }
            null to "The documents in S3 could not be listed: see the server's log"
        }

    /** The keys of deleted [project]'s documents in [store], listed now — or why they could not be. */
    private fun listDocuments(
        project: Project,
        store: ProjectDocumentsCleanup.ProjectDocuments,
    ): Pair<List<String>?, String?> =
        try {
            store.keys() to null
        } catch (e: Exception) {
            logger.warn(e) { "Project ${project.key} (${project.id}) is deleted, but its documents in S3 could not be listed: ${e.message}" }
            null to "The documents in S3 could not be listed: see the server's log"
        }

    private fun describe(counts: ProjectDeletionCounts): String =
        "${counts.tasks} task(s), ${counts.bugFixes} bug fix(es), ${counts.repositories} repository(ies), ${counts.agents} agent(s), " +
            "${counts.chats} chat(s), ${counts.snapshots} snapshot(s)"

    private fun outcome(result: ProjectDeletionResult): String =
        listOf(
            when (result.directory) {
                ProjectDirectoryOutcome.MOVED_ASIDE -> "directory moved aside for removal"
                ProjectDirectoryOutcome.MISSING -> "no directory"
                ProjectDirectoryOutcome.FAILED -> "directory not moved: see the server's log"
            },
            when {
                result.documentsQueued != null -> "${result.documentsQueued} document(s) in S3 queued for deletion"
                result.documentsProblem != null -> result.documentsProblem
                else -> "no S3 store: no documents to delete"
            },
        ).joinToString("; ")

    companion object {
        /** The repositories' base when no setting names one — what every reader of the setting falls back to. */
        internal const val DEFAULT_REPOS_BASE = "/opt/repos"

        /** A project's directory name, as the database's `ck_projects_storage_key` has it — not the root project's empty one. */
        private val STORAGE_KEY = Regex("^[a-z0-9][a-z0-9-]{0,62}$")

        /**
         * The directory [resolved] names — the repositories' base as a project reads it — when it is [storageKey]'s own: a
         * directory name of its own, sitting strictly under `{base}/.projects/` once normalized. Null for anything else: an
         * empty or malformed key, a path that leaves `.projects/` or is `.projects/` itself.
         */
        internal fun projectDirectory(
            resolved: String,
            storageKey: String,
        ): Path? {
            if (!STORAGE_KEY.matches(storageKey)) return null
            val directory = Path.of(resolved).toAbsolutePath().normalize()
            val projectsDir = directory.parent ?: return null
            val inside = projectsDir.fileName?.toString() == DeliverySettingsResolver.PROJECTS_DIR && projectsDir.parent != null
            return directory.takeIf { inside && it.fileName.toString() == storageKey && it.startsWith(projectsDir) && it != projectsDir }
        }
    }
}
