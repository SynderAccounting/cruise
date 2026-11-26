package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianConnect
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianStatus
import com.synder.cruise.security.Caller
import com.synder.cruise.security.dto.CompleteJiraConnectRequest
import com.synder.cruise.security.dto.StartJiraConnectResponse
import com.synder.cruise.tenancy.TenantContext
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import java.time.Duration
import java.util.UUID
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Organization settings → Connections → Jira → Connect with Atlassian, over the request's organization — never the
 * client's. Its MANAGERs only. The started connection's nonce lives in an HttpOnly cookie sent back to these endpoints alone,
 * so a code that reaches another browser completes nothing there.
 */
@RestController
@RequestMapping(OrgJiraAtlassianController.PATH)
@PreAuthorize("hasRole('MANAGER')")
class OrgJiraAtlassianController(
    private val connect: JiraAtlassianConnect,
) {
    @GetMapping
    fun get(): ResponseEntity<JiraAtlassianStatus> = ResponseEntity.ok(connect.status(orgId()))

    @PostMapping("/start")
    fun start(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<StartJiraConnectResponse> {
        val started = connect.start(orgId(), callerEmail())
        setNonce(request, response, started.nonce, JiraAtlassianConnect.TTL)
        return ResponseEntity.ok(StartJiraConnectResponse(started.authorizeUrl))
    }

    @PostMapping("/complete")
    @Audited(action = "connect-jira-atlassian", module = "settings")
    fun complete(
        @Valid @RequestBody body: CompleteJiraConnectRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<JiraAtlassianStatus> {
        val nonce = request.cookies?.firstOrNull { it.name == JiraAtlassianConnect.NONCE_COOKIE }?.value
        setNonce(request, response, "", Duration.ZERO)
        val status = connect.complete(orgId(), callerEmail(), body.state, body.code, nonce)
        AuditNote.set("Connected Jira through Atlassian: ${status.siteUrl} as ${status.account}")
        return ResponseEntity.ok(status)
    }

    @DeleteMapping
    @Audited(action = "disconnect-jira-atlassian", module = "settings")
    fun disconnect(): ResponseEntity<JiraAtlassianStatus> {
        val orgId = orgId()
        val removed = connect.disconnect(orgId)
        AuditNote.set(if (removed) "Disconnected Jira from Atlassian" else "Disconnect: Jira was not connected through Atlassian")
        return ResponseEntity.ok(connect.status(orgId))
    }

    private fun setNonce(
        request: HttpServletRequest,
        response: HttpServletResponse,
        value: String,
        maxAge: Duration,
    ) {
        val cookie =
            ResponseCookie
                .from(JiraAtlassianConnect.NONCE_COOKIE, value)
                .httpOnly(true)
                .secure(request.isSecure)
                .sameSite("Lax")
                .path(PATH)
                .maxAge(maxAge)
                .build()
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString())
    }

    private fun orgId(): UUID =
        TenantContext.get()?.takeUnless { it.isPlatform }?.orgId
            ?: throw AccessDeniedException("Open an organization to connect its Jira")

    private fun callerEmail(): String = Caller.email() ?: throw AccessDeniedException("Sign in to connect Jira")

    companion object {
        const val PATH = "/api/org/jira/atlassian"
    }
}
