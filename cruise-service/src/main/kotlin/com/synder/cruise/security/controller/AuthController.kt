package com.synder.cruise.security.controller

import com.synder.cruise.email.EmailSettings
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.OAuth2AuthenticationSuccessHandler
import com.synder.cruise.security.PendingAuthCodes
import com.synder.cruise.security.SecurityContexts
import com.synder.cruise.security.SignInLimits
import com.synder.cruise.security.SignInProviders
import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.dto.AuthOptionsResponse
import com.synder.cruise.security.dto.AuthResponse
import com.synder.cruise.security.dto.CliCodeResponse
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.dto.UserResponse
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.service.AuthService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import java.time.Duration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/api/auth")
class AuthController(
    private val authService: AuthService,
    private val oAuth2SuccessHandler: OAuth2AuthenticationSuccessHandler,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val signInLimits: SignInLimits,
    private val signUpSettings: SignUpSettings,
    private val emailSettings: EmailSettings,
    private val pendingCodes: PendingAuthCodes,
    private val accessTokens: AccessTokenAuthenticator,
    private val signInProviders: SignInProviders,
    private val securityContexts: SecurityContexts,
) {
    /**
     * What the sign-in and sign-up screens and the CLI learn before anybody has signed in: which email domains this portal
     * lets in, whether its sign-up form makes accounts, the pages it links under "Create account", whether it sends email
     * at all, and the services it signs in with.
     */
    @GetMapping("/options")
    fun options(): AuthOptionsResponse {
        val mode = signUpSettings.mode()
        return AuthOptionsResponse(
            allowedEmailDomains = if (allowedEmailDomains.anyAccount) listOf(AllowedEmailDomains.ANY) else allowedEmailDomains.domains,
            signupMode = mode.name,
            signUp = mode != SignupMode.CLOSED,
            termsUrl = signUpSettings.termsUrl(),
            privacyUrl = signUpSettings.privacyUrl(),
            emailDelivery = emailSettings.deliveryOn(),
            providers = signInProviders.available().map { it.name },
        )
    }

    @PostMapping("/login")
    fun login(
        @Valid @RequestBody request: LoginRequest,
        http: HttpServletRequest,
    ): ResponseEntity<AuthResponse> {
        signInLimits.login(request.email, http.remoteAddr)
        return ResponseEntity.ok(authService.login(request))
    }

    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody request: RefreshTokenRequest,
        http: HttpServletRequest,
    ): ResponseEntity<AuthResponse> {
        signInLimits.refresh(request.refreshToken, http.remoteAddr)
        return ResponseEntity.ok(authService.refresh(request))
    }

    /**
     * Signing out on the server: the refresh token's session ends, so neither it nor a copy of it renews anything again, and
     * so does the browser's HTTP session, so the cookie a Google sign-in leaves authenticates nothing afterwards. Open to
     * anybody — the token is the proof — and answered alike whatever it was, so it tells nothing about tokens.
     */
    @PostMapping("/logout")
    fun logout(
        @Valid @RequestBody body: RefreshTokenRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<Void> {
        authService.signOut(body.refreshToken)
        securityContexts.forget(request, response)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/me")
    fun me(authentication: Authentication): ResponseEntity<UserResponse> =
        ResponseEntity.ok(
            authService.getCurrentUser(authentication.name, authentication.authorities.mapNotNull { it.authority?.removePrefix("ROLE_") }),
        )

    /**
     * A one-time code for the Cruise CLI: its browser sign-in by password ends on the CLI page, which hands the
     * code to the CLI's loopback; the CLI redeems it at [exchangeOAuth2Code] as it does after a Google sign-in. The tokens
     * are the signed-in person's own. The code is a token pair whose refresh token renews itself, so it is made only from the
     * access token the CLI page's sign-in has just made: a bearer token younger than [CLI_CODE_TOKEN_AGE] — never the browser's
     * session, which the security filter does not even look at here. Counted as a code exchange is,
     * against the client's address, and against the person.
     */
    @PostMapping("/cli-code")
    fun cliCode(
        @RequestHeader(HttpHeaders.AUTHORIZATION, required = false) authorization: String?,
        http: HttpServletRequest,
    ): CliCodeResponse {
        signInLimits.exchange(http.remoteAddr)
        val user =
            accessTokens.freshUserOf(authorization, CLI_CODE_TOKEN_AGE)
                ?: throw ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "A code for the Cruise CLI needs a sign-in of the last minute: sign in again",
                )
        signInLimits.cliCode(user.username)
        return CliCodeResponse(pendingCodes.issueForCli(authService.tokensFor(user)))
    }

    /**
     * A sign-in's one-time code exchanged for its tokens: a browser's code with the cookie the sign-in left in that
     * browser, the Cruise CLI's code from the CLI itself — never from a page ([PendingAuthCodes]).
     */
    @PostMapping("/oauth2/exchange")
    fun exchangeOAuth2Code(
        @RequestParam code: String,
        http: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<AuthResponse> {
        signInLimits.exchange(http.remoteAddr)
        val tokens =
            oAuth2SuccessHandler.exchangeCode(code, http, response)
                ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(tokens)
    }

    companion object {
        /** How fresh the access token a CLI code is asked for with must be: the CLI page asks right after its own sign-in. */
        val CLI_CODE_TOKEN_AGE: Duration = Duration.ofSeconds(60)
    }
}
