package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.ProjectTokenRequest
import com.synder.cruise.security.dto.ProjectsTokenRequest
import com.synder.cruise.security.dto.SingleTokenTestResult
import com.synder.cruise.security.dto.TestGithubRequest
import com.synder.cruise.security.dto.UserTokensResponse
import com.synder.cruise.security.service.UserTokenService
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * A person's own GitHub tokens, one per project: a token belongs to one project, and their work in a project runs under
 * the one they saved for it, else under the portal's shared token ([UserTokenService]).
 */
@RestController
@RequestMapping("/api/users/me/tokens")
// Not role-gated: every path here is /me and the principal decides whose record is read or written, so a
// user can only ever reach their own tokens. Roles gate the shared configuration in SettingsController.
@PreAuthorize("isAuthenticated()")
class UserTokenController(
    private val userTokenService: UserTokenService,
) {
    @GetMapping
    fun getTokens(
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<UserTokensResponse> = ResponseEntity.ok(userTokenService.getTokens(user.username))

    /**
     * The person's GitHub token for one project they reach: saved, or — blank — cleared. 404 for a project they do not reach.
     * Answers their tokens as [getTokens] does.
     */
    @PutMapping("/projects/{projectId}")
    fun updateProjectToken(
        @AuthenticationPrincipal user: UserDetails,
        @PathVariable projectId: UUID,
        @RequestBody request: ProjectTokenRequest,
    ): ResponseEntity<UserTokensResponse> = ResponseEntity.ok(userTokenService.setProjectToken(user.username, projectId, request.githubToken))

    /**
     * One GitHub token saved for several projects they reach at once — all of them, or none: 404 naming a project they do not
     * reach, 400 for a blank token or no project. Answers their tokens as [getTokens] does.
     */
    @PutMapping("/projects")
    fun updateProjectsToken(
        @AuthenticationPrincipal user: UserDetails,
        @RequestBody request: ProjectsTokenRequest,
    ): ResponseEntity<UserTokensResponse> =
        ResponseEntity.ok(userTokenService.setTokenForProjects(user.username, request.projectIds, request.githubToken))

    /** Tests a GitHub token on a project's repositories: the one typed in, else the one saved for the project the body names. */
    @PostMapping("/test/github")
    fun testGithub(
        @AuthenticationPrincipal user: UserDetails,
        @RequestBody(required = false) request: TestGithubRequest?,
    ): ResponseEntity<SingleTokenTestResult> {
        val projectId = requireNotNull(request?.projectId) { "Name the project whose GitHub token to test: a token is one project's." }
        return ResponseEntity.ok(userTokenService.testGithub(user.username, request?.token, projectId))
    }
}
