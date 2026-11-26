package com.synder.cruise.security.controller

import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.OAuth2AuthenticationSuccessHandler
import com.synder.cruise.security.ProviderSignIn
import com.synder.cruise.security.SignInIntents
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.dto.AddressResponse
import com.synder.cruise.security.dto.ConfirmSignInRequest
import com.synder.cruise.security.dto.EmailRequest
import com.synder.cruise.security.dto.PasswordResetRequest
import com.synder.cruise.security.dto.RefusalResponse
import com.synder.cruise.security.dto.SignInCodeResponse
import com.synder.cruise.security.dto.SignUpRequest
import com.synder.cruise.security.dto.VerifyEmailRequest
import com.synder.cruise.security.dto.VerifyEmailResponse
import com.synder.cruise.security.service.AccountCreation
import com.synder.cruise.security.service.PasswordResetService
import com.synder.cruise.security.service.SignUpService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Making an account and the links the portal mails: sign-up, a new confirmation link, the confirmation itself
 * — which sets the account's password — and "Forgot password?" with its reset link.
 * Public — nobody is signed in to use them, and a token or session a request carries is not looked at
 * (`SecurityConfiguration`, `JwtAuthenticationFilter.SIGN_IN_PATHS`). A form that mails a link answers 202 whatever the
 * address, so nothing here tells whether an address has an account.
 */
@RestController
@RequestMapping("/api/auth")
class AccountController(
    private val signUpService: SignUpService,
    private val passwordResetService: PasswordResetService,
    private val providerSignIn: ProviderSignIn,
    private val signIns: OAuth2AuthenticationSuccessHandler,
    private val intents: SignInIntents,
    private val limits: SignUpLimits,
) {
    @PostMapping("/signup")
    fun signUpService(
        @Valid @RequestBody request: SignUpRequest,
        http: HttpServletRequest,
    ): ResponseEntity<AddressResponse> = accepted(signUpService.signUp(request, http.remoteAddr))

    @PostMapping("/email/resend")
    fun resend(
        @Valid @RequestBody request: EmailRequest,
    ): ResponseEntity<AddressResponse> {
        signUpService.resend(request.email)
        return accepted(AccountCreation.normalized(request.email))
    }

    @PostMapping("/email/verify")
    fun verify(
        @Valid @RequestBody request: VerifyEmailRequest,
        http: HttpServletRequest,
    ): VerifyEmailResponse = signUpService.verify(request.token, request.password, http.remoteAddr)

    @PostMapping("/password/forgot")
    fun forgot(
        @Valid @RequestBody request: EmailRequest,
        http: HttpServletRequest,
    ): ResponseEntity<AddressResponse> {
        passwordResetService.forgot(request.email, http.remoteAddr)
        return accepted(AccountCreation.normalized(request.email))
    }

    @PostMapping("/password/reset")
    fun reset(
        @Valid @RequestBody request: PasswordResetRequest,
        http: HttpServletRequest,
    ): AddressResponse = AddressResponse(passwordResetService.reset(request.token, request.password, http.remoteAddr))

    /**
     * The mailed link of an Atlassian sign-in opened: taken only with the cookie of the browser that asked for it,
     * once, within its thirty minutes. Answers the one-time code `/oauth2/callback` exchanges — which also hands it to the
     * Cruise CLI's loopback when the CLI started the sign-in. The cookie is ended either way. Counted as a link's submit is.
     */
    @PostMapping("/sign-in/confirm")
    fun confirmSignIn(
        @Valid @RequestBody request: ConfirmSignInRequest,
        http: HttpServletRequest,
        response: HttpServletResponse,
    ): SignInCodeResponse {
        limits.submit(http.remoteAddr)
        val nonce = intents.confirmationNonce(http)
        intents.clearConfirmationCookie(http, response)
        val user = providerSignIn.confirm(request.token, nonce)
        return SignInCodeResponse(signIns.codeFor(user, http, response))
    }

    /** A refusal with its reason's code, which the pages read: `{message, code}`. */
    @ExceptionHandler(AccountRefusal::class)
    fun refused(e: AccountRefusal): ResponseEntity<RefusalResponse> = ResponseEntity.status(e.status).body(RefusalResponse(e.message, e.code))

    private fun accepted(email: String) = ResponseEntity.status(HttpStatus.ACCEPTED).body(AddressResponse(email))
}
