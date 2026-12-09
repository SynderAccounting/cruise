package com.synder.cruise.security.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.dto.OrganizationDeletionPreview
import com.synder.cruise.security.dto.OrganizationDeletionResult
import com.synder.cruise.security.dto.ProjectDeletionBlocker
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * A platform admin deleting an organization for good: one its manager closed (ARCHIVED) or the platform suspended. Each of
 * its projects goes the way a deleted project goes ([ProjectDeletionService.delete]) — its rows, its directory and, unless they
 * are kept, its documents in S3 — a live one of a suspended organization archived first; then the organization's row, which
 * the database cascades to its members, invitations, settings, prompts, integrations, skills and credit pauses, its audit rows
 * keeping their history with no organization; then its own directory, moved aside and removed in the background
 * ([OrganizationCleanup]). People's accounts stay: whoever has no other organization starts again from the welcome page.
 * GitHub, Jira and Slack are left alone.
 *
 * Refused: an organization still active (its manager closes it, or a platform admin suspends it, first), one with a session
 * running in any project, and a confirmation that is not exactly its slug. A project that fails to go stops the delete there:
 * the organization stays without the projects that went, and the delete may be asked again.
 */
@Service
class OrganizationDeletionService(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val projectDeletionService: ProjectDeletionService,
    private val cleanup: OrganizationCleanup,
    private val settings: DeliverySettingsResolver,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** What deleting organization [orgId] would take, and what refuses it now. */
    fun preview(orgId: UUID): OrganizationDeletionPreview {
        val organization = organizationOf(orgId)
        val previews = projects.findByOrgIdOrderByCreatedAtAsc(orgId).map { projectDeletionService.preview(orgId, checkNotNull(it.id)) }
        return OrganizationDeletionPreview(
            organizationId = orgId.toString(),
            slug = organization.slug,
            name = organization.name,
            status = organization.status.name,
            members = members.countByOrgId(orgId),
            projects = previews,
            directory = "${DeliverySettingsResolver.PROJECTS_DIR}/${SkillDirectories.ORGANIZATION_PREFIX}$orgId",
            documentsInS3 = previews.any { it.documentsInS3 },
            blockers = blockers(organization).map { ProjectDeletionBlocker(it.code, it.message) },
        )
    }

    /**
     * Deletes organization [orgId], as [by], when [confirm] is exactly its slug: its projects one by one — with [deleteDocuments],
     * their documents in S3 too — then its row, then its directory. The audit note says what went with it.
     */
    fun delete(
        orgId: UUID,
        confirm: String?,
        deleteDocuments: Boolean,
        by: String,
    ): OrganizationDeletionResult {
        refuseIfBlocked(organizationOf(orgId), confirm)
        archiveLiveProjects(orgId, confirm, by)
        val deleted =
            projects.findByOrgIdOrderByCreatedAtAsc(orgId).map { project ->
                projectDeletionService.delete(orgId, checkNotNull(project.id), project.key, by, deleteDocuments)
            }
        val organization =
            checkNotNull(
                transaction.execute {
                    val organization = lock(orgId)
                    refuseIfBlocked(organization, confirm)
                    check(projects.findByOrgIdOrderByCreatedAtAsc(orgId).isEmpty()) { "${organization.name} has a project again: delete it again" }
                    organizations.delete(organization)
                    organizations.flush()
                    organization
                },
            )
        // Its settings rows went with it: nothing read of them may stay cached.
        settings.evict()
        val directory = cleanup.removeDirectory(orgId, organization.name, by)
        val result =
            OrganizationDeletionResult(orgId.toString(), organization.name, organization.slug, deleted, directory, cleanupInBackground = true)
        val note =
            "Deleted organization ${organization.name} (${organization.slug}) and its ${deleted.size} project(s)" +
                deleted.joinToString("") { "; ${it.key}: ${ProjectDeletionNotes.outcome(it)}" }
        AuditNote.set(note)
        logger.info { "$note — by $by" }
        return result
    }

    /** Archives the projects of [orgId] still live — a suspended organization's — so each is deleted as an archived one. */
    private fun archiveLiveProjects(
        orgId: UUID,
        confirm: String?,
        by: String,
    ) {
        val archivedBy = users.findByEmail(by)?.id
        transaction.executeWithoutResult {
            refuseIfBlocked(lock(orgId), confirm)
            val live = projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId)
            val now = Instant.now()
            live.forEach { project ->
                project.archivedAt = now
                project.archivedBy = archivedBy
            }
            projects.saveAll(live)
        }
    }

    /** Refuses deleting [organization] now: its first blocker, else a [confirm] that is not exactly its slug. */
    private fun refuseIfBlocked(
        organization: Organization,
        confirm: String?,
    ) {
        blockers(organization).firstOrNull()?.let { throw it }
        if (confirm != organization.slug) throw AdminRefusal.confirmationMismatch("the organization's slug, ${organization.slug}")
    }

    /** What refuses deleting [organization] now, in the order they are checked: its status, then sessions running in its projects. */
    private fun blockers(organization: Organization): List<AdminRefusal> {
        val running =
            projects
                .findByOrgIdOrderByCreatedAtAsc(checkNotNull(organization.id))
                .filter { projectDeletionService.runningIn(it) > 0 }
                .map { it.name }
        return listOfNotNull(
            AdminRefusal
                .conflict(
                    AdminRefusal.NOT_CLOSED,
                    "${organization.name} is active: only a closed or suspended organization is deleted — its manager closes it, or suspend it first",
                ).takeIf { organization.status != OrganizationStatus.ARCHIVED && organization.status != OrganizationStatus.SUSPENDED },
            AdminRefusal
                .conflict(AdminRefusal.SESSIONS_RUNNING, "Stop the running sessions of ${running.joinToString(", ")} first")
                .takeIf { running.isNotEmpty() },
        )
    }

    private fun organizationOf(orgId: UUID): Organization =
        organizations.findById(orgId).orElse(null) ?: throw NotFoundException("Organization not found: $orgId")

    /** Locks organization [orgId]'s row until the transaction ends, as a project's archive and delete lock it. */
    private fun lock(orgId: UUID): Organization = organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")
}
