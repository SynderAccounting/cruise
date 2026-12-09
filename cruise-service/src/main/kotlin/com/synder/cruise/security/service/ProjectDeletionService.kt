package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.ChatSessionRunner
import com.synder.cruise.security.dto.ProjectDeletionBlocker
import com.synder.cruise.security.dto.ProjectDeletionCounts
import com.synder.cruise.security.dto.ProjectDeletionPreview
import com.synder.cruise.security.dto.ProjectDeletionResult
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A platform admin deleting an archived project for good: its row goes and the database cascades every project table, its
 * settings rows, invitation grants and credit pauses; `users.last_project_id` and `audit_logs.project_id` become empty, the
 * organization's log keeping its history. Where its documents are is read before ([ProjectLeftovers]) — as the project, its
 * own S3 connection included — while its settings rows still exist. Once the delete commits, its directory
 * `{repos base}/.projects/{storage key}` is moved aside and — unless they are kept — its documents under exactly
 * `{folder}/{storage key}/` are listed, both at once; [ProjectCleanup] removes them in the background and says how in the
 * platform's log. Neither ever undoes the delete. GitHub, Jira and Slack are left alone. The project cap frees a place.
 *
 * Refused, after the organization's row is locked as an archive locks it: a project not archived (its MANAGER archives
 * it first), one with a session running (a task's phase, a bug fix, a chat turn), and a confirmation that is not exactly
 * its key. It names the organization and the project explicitly: the request runs as nobody, and every statement it makes
 * is on tables no tenant filters, or native with the project named.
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
    private val leftovers: ProjectLeftovers,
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
            directory = "${DeliverySettingsResolver.PROJECTS_DIR}/${project.storageKey}",
            blockers = blockers(project).map { ProjectDeletionBlocker(it.code, it.message) },
            documentsInS3 = leftovers.locateDocuments(tenantOf(project)).inS3,
        )
    }

    /**
     * Deletes project [projectId] of organization [orgId], as [by], when [confirm] is exactly its key: the row in a transaction
     * of its own; then its directory moved aside and — with [deleteDocuments] — its S3 documents listed, removed in the
     * background. The audit note says what went with it.
     */
    fun delete(
        orgId: UUID,
        projectId: UUID,
        confirm: String?,
        by: String,
        deleteDocuments: Boolean = true,
    ): ProjectDeletionResult {
        // Checked again under the lock below; first here, so a refused delete reads no connection.
        val before = projectOf(orgId, projectId)
        refuseIfBlocked(before, confirm)
        // Before the delete: the project's settings rows — an S3 connection of its own among them — go with its row.
        val located = leftovers.locateDocuments(tenantOf(before))
        val directory = leftovers.directoryOf(before)
        val (project, organization, counts) =
            checkNotNull(
                transaction.execute {
                    val organization = organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")
                    val project = projectOf(orgId, projectId)
                    refuseIfBlocked(project, confirm)
                    val counts = countsOf(projectId)
                    projects.delete(project)
                    projects.flush()
                    Triple(project, organization.name, counts)
                },
            )
        // Its settings rows went with it: nothing read of them may stay cached.
        settings.evict()
        val moved = cleanup.moveAside(directory, project.storageKey)
        val store = located.store?.takeIf { deleteDocuments }
        val (keys, listProblem) = store?.let { leftovers.listDocuments(project, it) } ?: (null to null)
        val documentsProblem = (located.problem ?: listProblem)?.takeIf { deleteDocuments }
        val documentsKept = !deleteDocuments && located.inS3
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
                documentsKept = documentsKept,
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
                documentsKept = documentsKept,
            )
        val note =
            "Deleted project ${project.key} (${project.name}) of $organization: ${ProjectDeletionNotes.describe(counts)}; " +
                ProjectDeletionNotes.outcome(result)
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

    /** How many sessions run in [project] now: its tasks' phases, its bug fixes and its chats' turns. */
    fun runningIn(project: Project): Long {
        val projectId = checkNotNull(project.id)
        val turns = chatTurns.runningChats().takeIf { it.isNotEmpty() }?.let { chats.countInProject(projectId, it) } ?: 0
        return tasks.countRunningInProject(projectId) + bugFixes.countRunningInProject(projectId) + turns
    }

    /** What refuses deleting [project] now, in the order they are checked. */
    private fun blockers(project: Project): List<AdminRefusal> {
        val running = runningIn(project)
        return listOfNotNull(
            AdminRefusal
                .conflict(AdminRefusal.NOT_ARCHIVED, "Only an archived project is deleted: its manager archives it first")
                .takeIf { project.archivedAt == null },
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

    private fun tenantOf(project: Project) = Tenant(project.orgId, project.id, project.storageKey)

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
}
