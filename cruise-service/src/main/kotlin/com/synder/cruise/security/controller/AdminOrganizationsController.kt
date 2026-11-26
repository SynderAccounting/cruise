package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.integration.Integration
import com.synder.cruise.security.dto.AdminOrganizationDetail
import com.synder.cruise.security.dto.AdminOrganizationIntegration
import com.synder.cruise.security.dto.AdminOrganizationResponse
import com.synder.cruise.security.dto.EngineSubscriptionsRequest
import com.synder.cruise.security.dto.LocalSessionsRequest
import com.synder.cruise.security.dto.OrganizationIntegrationRequest
import com.synder.cruise.security.dto.OutboundExemptRequest
import com.synder.cruise.security.dto.ProjectDeletionPreview
import com.synder.cruise.security.dto.ProjectDeletionResult
import com.synder.cruise.security.dto.QaRequest
import com.synder.cruise.security.dto.SessionLimitRequest
import com.synder.cruise.security.dto.SuspendOrganizationRequest
import com.synder.cruise.security.service.AdminOrganizationDetailsService
import com.synder.cruise.security.service.OrganizationAdministrationService
import com.synder.cruise.security.service.OrganizationIntegrationsService
import com.synder.cruise.security.service.ProjectDeletionService
import com.synder.cruise.tenancy.domain.OrganizationStatus
import java.util.UUID
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The platform's administration of organizations: every organization's metadata; suspend, resume,
 * the local-sessions and outbound-exemption switches and its own session limit ([OrganizationAdministrationService]), and which
 * integrations the platform restricts it is allowed ([OrganizationIntegrationsService]). A platform ADMIN's alone
 * (`SecurityConfiguration`, and here), whatever their own organization and its state: the request runs as nobody, so each
 * change is audited in the platform's own log — no organization — with a note naming the organization it was made to, and
 * the organization as its target ([AuditNote.target]), refusals included: the organization's page lists the platform's
 * actions on it by that.
 */
@RestController
@RequestMapping("/api/admin/organizations")
@PreAuthorize("hasRole('ADMIN')")
class AdminOrganizationsController(
    private val organizationAdministrationService: OrganizationAdministrationService,
    private val adminOrganizationDetailsService: AdminOrganizationDetailsService,
    private val projectDeletionService: ProjectDeletionService,
    private val organizationIntegrationsService: OrganizationIntegrationsService,
) {
    @GetMapping
    fun list(
        @RequestParam(required = false) status: OrganizationStatus?,
    ): List<AdminOrganizationResponse> = organizationAdministrationService.list(status)

    /** One organization's page: its metadata, counts, connections set or not, and projects. */
    @GetMapping("/{id}")
    fun detail(
        @PathVariable id: UUID,
    ): AdminOrganizationDetail = adminOrganizationDetailsService.of(id)

    @PostMapping("/{id}/suspend")
    @Audited(action = "suspend-organization", module = "platform")
    fun suspend(
        @PathVariable id: UUID,
        @RequestBody request: SuspendOrganizationRequest,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        return organizationAdministrationService.suspend(id, request.reason, authentication.name).also {
            // Last: stopping its sessions writes notes of its own on the way.
            AuditNote.set("Suspended ${it.name}: ${it.statusReason}")
        }
    }

    @PostMapping("/{id}/resume")
    @Audited(action = "resume-organization", module = "platform")
    fun resume(
        @PathVariable id: UUID,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        return organizationAdministrationService.resume(id, authentication.name).also { AuditNote.set("Resumed ${it.name}") }
    }

    @PutMapping("/{id}/local-sessions")
    @Audited(action = "set-organization-local-sessions", module = "platform")
    fun localSessions(
        @PathVariable id: UUID,
        @RequestBody request: LocalSessionsRequest,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        return organizationAdministrationService.setLocalSessions(id, enabled, authentication.name).also {
            AuditNote.set("Local sessions of ${it.name} ${if (enabled) "on" else "off"}")
        }
    }

    /**
     * Lets the organization's work reach any address — `{"enabled": true}` — or holds it to public https addresses again
     * (`false`), as an organization is held unless exempted ([com.synder.cruise.integration.OutboundAddressPolicy]).
     */
    @PutMapping("/{id}/outbound-exempt")
    @Audited(action = "set-organization-outbound-exempt", module = "platform")
    fun outboundExempt(
        @PathVariable id: UUID,
        @RequestBody request: OutboundExemptRequest,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        return organizationAdministrationService.setOutboundExempt(id, enabled, authentication.name).also {
            AuditNote.set(
                "Outbound address checks of ${it.name} ${if (enabled) "off: it may reach any address" else "on: public https addresses only"}",
            )
        }
    }

    /**
     * Lets the organization's projects run Codex and Gemini by subscription — `{"enabled": true}`, a login kept on this
     * server — or holds them to their API keys again (`false`), as an organization is held unless allowed
     * ([com.synder.cruise.delivery.engine.EngineSubscriptionPolicy]).
     */
    @PutMapping("/{id}/engine-subscriptions")
    @Audited(action = "set-organization-engine-subscriptions", module = "platform")
    fun engineSubscriptions(
        @PathVariable id: UUID,
        @RequestBody request: EngineSubscriptionsRequest,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        return organizationAdministrationService.setEngineSubscriptions(id, enabled, authentication.name).also {
            AuditNote.set("Codex and Gemini by subscription ${if (enabled) "allowed" else "not allowed"} in ${it.name}")
        }
    }

    /**
     * Gives the organization QA — `{"enabled": true}`: the phases after Review, the QA role, the QA settings and the QA
     * agents — or takes it away (`false`), which is refused (409) while one of its tasks sits in a QA phase
     * ([com.synder.cruise.delivery.service.QaFeature]).
     */
    @PutMapping("/{id}/qa")
    @Audited(action = "set-organization-qa", module = "platform")
    fun qa(
        @PathVariable id: UUID,
        @RequestBody request: QaRequest,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        return organizationAdministrationService.setQa(id, enabled, authentication.name).also {
            AuditNote.set("QA of ${it.name} ${if (enabled) "on" else "off"}")
        }
    }

    /**
     * How many agent sessions the organization may hold at once on this server, of its own: `{"limit": 2}` — 1 or more,
     * held to the server's limit whatever it says — or `{"limit": null}` for none of its own, the server's limit
     * alone. Below 1 is a bad request, and so is a body without `limit` or with any other key
     * ([SessionLimitRequest.of]): it never removes a limit by accident. A new organization starts with 1.
     */
    @PutMapping("/{id}/session-limit")
    @Audited(action = "set-organization-session-limit", module = "platform")
    fun sessionLimit(
        @PathVariable id: UUID,
        @RequestBody json: Map<String, Any?>,
        authentication: Authentication,
    ): AdminOrganizationResponse {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val request = SessionLimitRequest.of(json)
        return organizationAdministrationService.setSessionLimit(id, request.limit, authentication.name).also {
            AuditNote.set(
                "Concurrent sessions of ${it.name}: ${request.limit?.let { limit -> "$limit of its own" } ?: "the server's limit alone"}",
            )
        }
    }

    /**
     * Allows the organization an integration the platform restricts, or may restrict, or not: `{"enabled": true|false}` —
     * allowed before it is restricted, it stays available once it is. One the platform never restricts (Jira, GitHub, Files,
     * Claude) and an unknown one are bad requests. Its settings stay either way.
     */
    @PutMapping("/{id}/integrations/{integration}")
    @Audited(action = "set-organization-integration", module = "platform")
    fun integration(
        @PathVariable id: UUID,
        @PathVariable integration: String,
        @RequestBody request: OrganizationIntegrationRequest,
        authentication: Authentication,
    ): AdminOrganizationIntegration {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        val named = Integration.named(integration) ?: throw IllegalArgumentException("Unknown integration: ${integration.take(40)}")
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        val changed = organizationIntegrationsService.set(id, named, enabled, authentication.name)
        AuditNote.set("${named.title} ${if (enabled) "allowed" else "not allowed"} to ${changed.organization}")
        return changed.integration
    }

    /** What deleting one of its projects would take, and what refuses it now: the dialog's preview. */
    @GetMapping("/{id}/projects/{projectId}/deletion")
    fun deletionPreview(
        @PathVariable id: UUID,
        @PathVariable projectId: UUID,
    ): ProjectDeletionPreview = projectDeletionService.preview(id, projectId)

    /**
     * Deletes one of its archived projects for good, [confirm] being exactly its key: the database row and all it cascades; its directory moved aside and
     * its S3 documents listed,
     * both removed in the background, which writes its own row in the platform's log.
     */
    @DeleteMapping("/{id}/projects/{projectId}")
    @Audited(action = "delete-project", module = "platform")
    fun deleteProject(
        @PathVariable id: UUID,
        @PathVariable projectId: UUID,
        @RequestParam(required = false) confirm: String?,
        authentication: Authentication,
    ): ProjectDeletionResult {
        AuditNote.target(AuditNote.ORGANIZATION, id)
        return projectDeletionService.delete(id, projectId, confirm, authentication.name)
    }
}
