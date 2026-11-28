package com.synder.cruise.delivery.external.controller

import com.synder.cruise.delivery.dto.AgentCreatedResponse
import com.synder.cruise.delivery.dto.AgentInfo
import com.synder.cruise.delivery.dto.AgentPermissions
import com.synder.cruise.delivery.dto.CreateAgentRequest
import com.synder.cruise.delivery.dto.UpdateAgentRequest
import com.synder.cruise.delivery.external.AgentBriefs
import com.synder.cruise.delivery.external.service.AgentRegistryService
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The agent registry, open to the people who run agents rather than to managers alone: a developer
 * registers the machine that will take their IMPLEMENT and REVIEW work, a tester the one that will take
 * QA. Everyone here sees every agent — the rules about who may CHANGE which row, and who may register
 * for which phase, are the service's, because they depend on the row and on the caller's roles rather
 * than on the endpoint.
 */
@RestController
@RequestMapping("/api/delivery/agents")
@PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD', 'DEVELOPER', 'QA')")
class AgentRegistryController(
    private val agentRegistryService: AgentRegistryService,
    private val agentBriefs: AgentBriefs,
) {
    /**
     * A brief by its key — `analyst`, `implement`, `qa` — as an agent of that family reads it from this portal, for people to
     * read under Settings → Agents.
     */
    @GetMapping("/briefs/{key}")
    fun brief(
        @PathVariable key: String,
    ): ResponseEntity<String> {
        val brief =
            AgentBriefs.Brief.byKey(key)
                ?: throw ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "no brief \"$key\" — there are ${AgentBriefs.Brief.entries.joinToString(", ") { it.key }}",
                )
        return briefResponse(agentBriefs.render(brief, portalUrl()))
    }

    /**
     * Every registered agent: what Who runs it offers, so a Product Owner who owns a task picks from it too, and what a demo
     * account sees on the Agents page.
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD', 'DEVELOPER', 'QA', 'PRODUCT_OWNER', 'DEMO')")
    fun list(): List<AgentInfo> = agentRegistryService.list()

    /** What this caller may do here — which phases they may register, and whose rows they may touch. */
    @GetMapping("/permissions")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD', 'DEVELOPER', 'QA', 'DEMO')")
    fun permissions(): AgentPermissions = agentRegistryService.permissions()

    @PostMapping
    fun create(
        @RequestBody body: CreateAgentRequest,
    ): AgentCreatedResponse = agentRegistryService.create(body)

    @PutMapping("/{id}")
    fun update(
        @PathVariable id: UUID,
        @RequestBody body: UpdateAgentRequest,
    ): AgentInfo = agentRegistryService.update(id, body)

    @PostMapping("/{id}/regenerate")
    fun regenerate(
        @PathVariable id: UUID,
    ): AgentCreatedResponse = agentRegistryService.regenerate(id)
}
