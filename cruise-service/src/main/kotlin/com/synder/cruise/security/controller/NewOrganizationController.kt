package com.synder.cruise.security.controller

import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.security.dto.CreateOrganizationRequest
import com.synder.cruise.security.dto.NewOrganizationResponse
import com.synder.cruise.security.dto.OrganizationCapabilities
import com.synder.cruise.security.dto.OrganizationCreatedResponse
import com.synder.cruise.security.dto.ProjectResponse
import com.synder.cruise.security.dto.ProjectStatus
import com.synder.cruise.security.service.OnboardingRefusal
import com.synder.cruise.security.service.OrganizationCreated
import com.synder.cruise.security.service.OrganizationOnboardingService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The new-organization wizard's endpoint: a signed-in person makes an organization and becomes its MANAGER
 * ([OrganizationOnboardingService]) — a person in no organization, or a member of others (several organizations per
 * person). Not under `/api/org/`, which acts on the request's organization: the new one is none of the caller's yet, and a
 * caller in none runs as nobody — the nobody gate lets them reach it (`JwtAuthenticationFilter.NOBODY_REACHES`). No role is
 * needed: whatever the caller holds in the request's organization says nothing of a new one. Refusals carry their reason's
 * code: `{message, code}`. Nothing in the answer names another organization: the new one's slug is the
 * creator's own to know, and a missing directory is said without the directory's name ([DIRECTORY_PROBLEM]), which could
 * carry a suffix that tells of another project's.
 */
@RestController
@RequestMapping("/api/organizations")
class NewOrganizationController(
    private val organizationOnboardingService: OrganizationOnboardingService,
    private val integrations: IntegrationAvailability,
) {
    @PostMapping
    fun create(
        @RequestBody request: CreateOrganizationRequest,
        authentication: Authentication,
        http: HttpServletRequest,
    ): ResponseEntity<OrganizationCreatedResponse> {
        val created = organizationOnboardingService.create(authentication.name, request, http.remoteAddr)
        return ResponseEntity.status(HttpStatus.CREATED).body(created.toResponse())
    }

    @ExceptionHandler(OnboardingRefusal::class)
    fun refused(e: OnboardingRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))

    private fun OrganizationCreated.toResponse(): OrganizationCreatedResponse {
        val orgId = organization.id!!
        return OrganizationCreatedResponse(
            organization =
                NewOrganizationResponse(
                    id = orgId.toString(),
                    slug = organization.slug,
                    name = organization.name,
                    website = organization.website,
                    status = organization.status.name,
                    localSessions = organization.localSessions,
                    capabilities =
                        OrganizationCapabilities(qa = organization.qaEnabled, integrations = integrations.availableTo(orgId).map { it.name }),
                ),
            // As the Projects page lists a project just made: its creator the one member, no task yet.
            project =
                project?.let { made ->
                    ProjectResponse(
                        id = made.project.id.toString(),
                        key = made.project.key,
                        name = made.project.name,
                        createdAt = made.project.createdAt,
                        createdBy = listOfNotNull(creator.firstName, creator.lastName).joinToString(" ").ifEmpty { creator.email },
                        archivedAt = null,
                        archivedBy = null,
                        members = 1,
                        tasksInProgress = 0,
                        status = ProjectStatus.NEW,
                        directoryProblem = made.directoryProblem?.let { DIRECTORY_PROBLEM },
                    )
                },
            projectProblem = projectProblem,
        )
    }

    private companion object {
        /** A first project whose directory was not made: said as the Projects page says it, without the directory's name. */
        const val DIRECTORY_PROBLEM = "Directory not created"
    }
}
