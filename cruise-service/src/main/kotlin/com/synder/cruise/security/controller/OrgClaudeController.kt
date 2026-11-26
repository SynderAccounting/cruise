package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.dto.ClaudeSubscriptionView
import com.synder.cruise.delivery.dto.ReplaceClaudeApiKeyRequest
import com.synder.cruise.delivery.dto.ReplaceClaudeSubscriptionRequest
import com.synder.cruise.delivery.dto.ResumeClaudeSubscriptionRequest
import com.synder.cruise.delivery.dto.SwitchClaudeMethodRequest
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.service.ClaudeAuthMethodService
import com.synder.cruise.delivery.engine.service.OrgClaudeSubscriptionService
import com.synder.cruise.security.Caller
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenantContext
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Organization settings → Connections → AI Engine API: the organization's Claude subscription and API key, Replace token, Set or
 * replace key, the switch of the method its projects run Claude by, and Resume, over the request's organization — never the
 * client's. Its MANAGERs only: a platform admin who does not manage it is refused like
 * anyone else. The token never leaves the server; an audit row names its last four characters at most.
 */
@RestController
@RequestMapping("/api/org/claude")
@PreAuthorize("hasRole('MANAGER')")
class OrgClaudeController(
    private val orgClaudeSubscriptionService: OrgClaudeSubscriptionService,
    private val claudeAuthMethodService: ClaudeAuthMethodService,
    private val users: UserRepository,
) {
    @GetMapping
    fun get(): ResponseEntity<ClaudeSubscriptionView> = ResponseEntity.ok(orgClaudeSubscriptionService.view(orgId()))

    @PutMapping
    @Audited(action = "replace-claude-subscription", module = "organization")
    fun replace(
        @Valid @RequestBody request: ReplaceClaudeSubscriptionRequest,
    ): ResponseEntity<ClaudeSubscriptionView> {
        val orgId = orgId()
        orgClaudeSubscriptionService.replace(orgId, request.token, request.owner, callerId())
        AuditNote.set("Replaced the Claude subscription: token ending …${request.token.trim().takeLast(LAST_SHOWN)}, owner ${request.owner.trim()}")
        return ResponseEntity.ok(orgClaudeSubscriptionService.view(orgId))
    }

    /** Set or replace the organization's Anthropic API key: its projects whose method is the API key run Claude by it. */
    @PutMapping("/api-key")
    @Audited(action = "replace-claude-api-key", module = "organization")
    fun replaceApiKey(
        @Valid @RequestBody request: ReplaceClaudeApiKeyRequest,
    ): ResponseEntity<ClaudeSubscriptionView> {
        val orgId = orgId()
        orgClaudeSubscriptionService.replaceApiKey(orgId, request.key, callerId())
        AuditNote.set("Replaced the Claude API key: key ending …${request.key.trim().takeLast(LAST_SHOWN)}")
        return ResponseEntity.ok(orgClaudeSubscriptionService.view(orgId))
    }

    /**
     * Switch: the organization's projects run Claude by [SwitchClaudeMethodRequest.method] — its default in Defaults for
     * projects; a project with its own choice keeps it.
     */
    @PutMapping("/method")
    @Audited(action = "switch-claude-method", module = "organization")
    fun switchMethod(
        @RequestBody request: SwitchClaudeMethodRequest,
    ): ResponseEntity<ClaudeSubscriptionView> {
        val orgId = orgId()
        val method = requireNotNull(AuthMethod.named(request.method)) { "method is SUBSCRIPTION or API_KEY, not \"${request.method.take(SHOWN)}\"" }
        claudeAuthMethodService.switchOrganization(orgId, method)
        AuditNote.set("Switched the organization's projects to Claude by ${if (method == AuthMethod.API_KEY) "the API key" else "the subscription"}")
        return ResponseEntity.ok(orgClaudeSubscriptionService.view(orgId))
    }

    @PostMapping("/resume")
    @Audited(action = "resume-claude-subscription", module = "organization")
    fun resume(
        @RequestBody(required = false) request: ResumeClaudeSubscriptionRequest?,
    ): ResponseEntity<ClaudeSubscriptionView> {
        val orgId = orgId()
        // A method that names neither credential is a bad request, never the subscription by default.
        val method = request?.method?.let { requireNotNull(AuthMethod.named(it)) { "method is SUBSCRIPTION or API_KEY, not \"${it.take(SHOWN)}\"" } }
        val resumed = orgClaudeSubscriptionService.resume(orgId, request?.projectId, callerId(), method)
        val whose = request?.projectId?.let { "project $it's" } ?: "the organization's"
        val what = if (method == AuthMethod.API_KEY) "Claude API key" else "Claude subscription"
        AuditNote.set(if (resumed) "Resumed $whose $what" else "Resume: $whose $what was not paused")
        return ResponseEntity.ok(orgClaudeSubscriptionService.view(orgId))
    }

    private fun orgId(): UUID =
        TenantContext.get()?.takeUnless { it.isPlatform }?.orgId
            ?: throw AccessDeniedException("Open an organization to manage its Claude subscription")

    private fun callerId(): UUID? = Caller.email()?.let(users::findByEmail)?.id

    private companion object {
        const val LAST_SHOWN = 4

        /** How much of a refused method its refusal repeats. */
        const val SHOWN = 40
    }
}
