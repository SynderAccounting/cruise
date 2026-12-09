package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.OrganizationDeletionPreview
import com.synder.cruise.security.dto.OrganizationDeletionResult
import com.synder.cruise.security.dto.ProjectDeletionPreview
import com.synder.cruise.security.dto.ProjectDeletionResult
import com.synder.cruise.security.service.OrganizationDeletionService
import com.synder.cruise.security.service.ProjectDeletionService
import java.util.UUID
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The platform's deletions for good, a platform ADMIN's alone: an archived project of an organization
 * ([ProjectDeletionService]) and a closed or suspended organization with all its projects ([OrganizationDeletionService]).
 * Each has a preview for its dialog and a delete confirmed by typing what names it — the project's key, the organization's
 * slug; with `deleteDocuments=false` the documents in S3 are kept. The request runs as nobody, so each delete is audited in the
 * platform's own log with the organization as its target ([AuditNote.target]); its background cleanup writes a row of its own.
 */
@RestController
@RequestMapping("/api/admin/organizations")
@PreAuthorize("hasRole('ADMIN')")
class AdminDeletionController(
    private val projectDeletionService: ProjectDeletionService,
    private val organizationDeletionService: OrganizationDeletionService,
) {
    /** What deleting one of its projects would take, and what refuses it now: the dialog's preview. */
    @GetMapping("/{id}/projects/{projectId}/deletion")
    fun projectDeletionPreview(
        @PathVariable id: UUID,
        @PathVariable projectId: UUID,
    ): ProjectDeletionPreview = projectDeletionService.preview(id, projectId)

    /**
     * Deletes one of its archived projects for good, [confirm] being exactly its key: the database row and all it cascades; its
     * directory moved aside and, with [deleteDocuments], its S3 documents listed — both removed in the background.
     */
    @DeleteMapping("/{id}/projects/{projectId}")
    @Audited(action = "delete-project", module = "platform")
    fun deleteProject(
        @PathVariable id: UUID,
        @PathVariable projectId: UUID,
        @RequestParam(required = false) confirm: String?,
        @RequestParam(defaultValue = "true") deleteDocuments: Boolean,
        authentication: Authentication,
    ): ProjectDeletionResult {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        return projectDeletionService.delete(id, projectId, confirm, authentication.name, deleteDocuments)
    }

    /** What deleting the organization would take, and what refuses it now: the dialog's preview. */
    @GetMapping("/{id}/deletion")
    fun organizationDeletionPreview(
        @PathVariable id: UUID,
    ): OrganizationDeletionPreview = organizationDeletionService.preview(id)

    /**
     * Deletes a closed or suspended organization for good, [confirm] being exactly its slug: each of its projects as a project's
     * delete does — with [deleteDocuments], their S3 documents too — then its row and all it cascades, then its own directory.
     */
    @DeleteMapping("/{id}")
    @Audited(action = "delete-organization", module = "platform")
    fun deleteOrganization(
        @PathVariable id: UUID,
        @RequestParam(required = false) confirm: String?,
        @RequestParam(defaultValue = "true") deleteDocuments: Boolean,
        authentication: Authentication,
    ): OrganizationDeletionResult {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        return organizationDeletionService.delete(id, confirm, deleteDocuments, authentication.name)
    }
}
