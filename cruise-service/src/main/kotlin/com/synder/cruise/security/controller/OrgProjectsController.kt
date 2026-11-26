package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.security.Caller
import com.synder.cruise.security.dto.CreateProjectRequest
import com.synder.cruise.security.dto.ProjectResponse
import com.synder.cruise.security.dto.ProjectStatus
import com.synder.cruise.security.dto.UpdateProjectRequest
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.CreatedProject
import com.synder.cruise.security.service.ProjectListingService
import com.synder.cruise.security.service.ProjectService
import com.synder.cruise.tenancy.TenantContext
import jakarta.validation.Valid
import java.util.UUID
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

private val logger = KotlinLogging.logger {}

/**
 * The Projects page's API over the caller's organization — the request's tenant names it, never the client — for its
 * MANAGERs only: a platform admin who does not manage it is refused like anyone else. Nobody deletes a project here: that
 * is the platform admin's, in the admin panel.
 */
@RestController
@RequestMapping("/api/org/projects")
@PreAuthorize("hasRole('MANAGER')")
class OrgProjectsController(
    private val projectService: ProjectService,
    private val projectListingService: ProjectListingService,
    private val users: UserRepository,
) {
    @GetMapping
    fun list(): ResponseEntity<List<ProjectResponse>> = ResponseEntity.ok(projectListingService.list(orgId()))

    @PostMapping
    @Audited(action = "create-project", module = "projects")
    fun create(
        @Valid @RequestBody request: CreateProjectRequest,
    ): ResponseEntity<ProjectResponse> {
        val orgId = orgId()
        val created = projectService.create(orgId, request.name, request.key, callerId())
        AuditNote.set("Created ${created.project.name} (${created.project.key})")
        return ResponseEntity.status(HttpStatus.CREATED).body(readBack(orgId, created))
    }

    /**
     * [created] as the page lists it. It is committed by now: when reading it back fails, the answer is a 201 all the same,
     * with what is known of it — the page's next list counts its people.
     */
    private fun readBack(
        orgId: UUID,
        created: CreatedProject,
    ): ProjectResponse {
        val project = created.project
        return try {
            projectListingService.get(orgId, project.id!!)
        } catch (e: Exception) {
            logger.warn(e) { "Project ${project.key} (${project.id}) is created, but could not be read back: ${e.message}" }
            ProjectResponse(
                id = project.id.toString(),
                key = project.key,
                name = project.name,
                createdAt = project.createdAt,
                createdBy = null,
                archivedAt = null,
                archivedBy = null,
                members = 0,
                tasksInProgress = 0,
                status = ProjectStatus.NEW,
                directoryProblem = created.directoryProblem,
            )
        }
    }

    /**
     * Renames, archives or restores the project, or switches QA off for it or back to its organization's: one at a time, so
     * a refused archive never leaves a rename half done.
     */
    @PatchMapping("/{projectId}")
    @Audited(action = "update-project", module = "projects")
    fun update(
        @PathVariable projectId: UUID,
        @Valid @RequestBody request: UpdateProjectRequest,
    ): ResponseEntity<ProjectResponse> {
        require(listOfNotNull(request.name, request.archived, request.qa).size == 1) { "Rename, archive, restore or switch QA: one at a time" }
        val orgId = orgId()
        val done =
            when {
                request.name != null -> "renamed to ${projectService.rename(orgId, projectId, request.name).name}"
                request.qa != null ->
                    (if (request.qa) "QA follows the organization" else "QA off").also {
                        projectService.setQa(
                            orgId,
                            projectId,
                            request.qa,
                        )
                    }
                request.archived == true -> "archived".also { projectService.archive(orgId, projectId, callerId()) }
                else -> "restored".also { projectService.restore(orgId, projectId) }
            }
        val project = projectListingService.get(orgId, projectId)
        AuditNote.set("${project.name} (${project.key}): $done")
        return ResponseEntity.ok(project)
    }

    private fun orgId(): UUID =
        TenantContext.get()?.takeUnless { it.isPlatform }?.orgId ?: throw AccessDeniedException("Open an organization to manage its projects")

    private fun callerId(): UUID? = Caller.email()?.let(users::findByEmail)?.id
}
