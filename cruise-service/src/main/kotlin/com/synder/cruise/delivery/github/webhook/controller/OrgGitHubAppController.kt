package com.synder.cruise.delivery.github.webhook.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.github.webhook.GitHubAppConnect
import com.synder.cruise.delivery.github.webhook.GitHubAppConnected
import com.synder.cruise.delivery.github.webhook.GitHubAppStatus
import com.synder.cruise.delivery.github.webhook.dto.CompleteGitHubAppConnectRequest
import com.synder.cruise.delivery.github.webhook.dto.StartGitHubAppConnectResponse
import com.synder.cruise.security.Caller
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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Organization settings → GitHub → the GitHub App, over the request's organization — never the client's. Its
 * MANAGERs only. The started connection's nonce lives in an HttpOnly cookie sent back to these endpoints alone, so a code
 * that reaches another browser completes nothing there.
 */
@RestController
@RequestMapping(OrgGitHubAppController.PATH)
@PreAuthorize("hasRole('MANAGER')")
class OrgGitHubAppController(
    private val connect: GitHubAppConnect,
) {
    @GetMapping
    fun get(): ResponseEntity<GitHubAppStatus> = ResponseEntity.ok(connect.status(orgId()))

    @PostMapping("/start")
    fun start(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<StartGitHubAppConnectResponse> {
        val started = connect.start(orgId(), callerEmail())
        setNonce(request, response, started.nonce, GitHubAppConnect.TTL)
        return ResponseEntity.ok(StartGitHubAppConnectResponse(started.authorizeUrl))
    }

    @PostMapping("/complete")
    @Audited(action = "connect-github-app", module = "settings")
    fun complete(
        @Valid @RequestBody body: CompleteGitHubAppConnectRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<GitHubAppConnected> {
        val nonce = request.cookies?.firstOrNull { it.name == GitHubAppConnect.NONCE_COOKIE }?.value
        setNonce(request, response, "", Duration.ZERO)
        val result = connect.complete(orgId(), callerEmail(), body.state, body.code, nonce)
        AuditNote.set(
            "Connected the GitHub App: ${result.connected.ifEmpty { listOf("no installation") }.joinToString()}" +
                (if (result.elsewhere.isEmpty()) "" else "; connected to another organization: ${result.elsewhere.joinToString()}"),
        )
        return ResponseEntity.ok(result)
    }

    @DeleteMapping("/installations/{installationId}")
    @Audited(action = "disconnect-github-app", module = "settings")
    fun disconnect(
        @PathVariable installationId: Long,
    ): ResponseEntity<GitHubAppStatus> {
        val orgId = orgId()
        val removed = connect.disconnect(orgId, installationId)
        AuditNote.set(
            if (removed) "Disconnected GitHub App installation $installationId" else "Disconnect: installation $installationId was not connected",
        )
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
                .from(GitHubAppConnect.NONCE_COOKIE, value)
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
            ?: throw AccessDeniedException("Open an organization to connect the GitHub App")

    private fun callerEmail(): String = Caller.email() ?: throw AccessDeniedException("Sign in to connect the GitHub App")

    companion object {
        const val PATH = "/api/org/github-app"
    }
}
