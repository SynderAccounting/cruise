package com.synder.cruise.security.controller

import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.dto.AuthResponse
import com.synder.cruise.security.dto.FirstAdminRequest
import com.synder.cruise.security.dto.FirstAdminStatusResponse
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.RefusalResponse
import com.synder.cruise.security.service.AuthService
import com.synder.cruise.security.service.FirstAdminSetupService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The setup page of a new installation ([FirstAdminSetupService]): whether it may be used, and the first platform administrator
 * made with the setup code from the portal's log — then signed in, as a password sign-in signs a person in. Public: nobody
 * has an account yet (`SecurityConfiguration`, `JwtAuthenticationFilter.SIGN_IN_PATHS`); an installation with an account
 * answers `needed: false` and refuses the rest with 409.
 */
@RestController
@RequestMapping("/api/auth/first-admin")
class FirstAdminController(
    private val firstAdminSetupService: FirstAdminSetupService,
    private val authService: AuthService,
) {
    @GetMapping
    fun status(): FirstAdminStatusResponse = FirstAdminStatusResponse(firstAdminSetupService.needed())

    @PostMapping
    fun create(
        @Valid @RequestBody request: FirstAdminRequest,
        http: HttpServletRequest,
    ): AuthResponse {
        val email = firstAdminSetupService.create(request.code, request.email, request.password, http.remoteAddr)
        return authService.login(LoginRequest(email = email, password = request.password))
    }

    /** A refusal with its reason's code, which the setup page reads: `{message, code}`. */
    @ExceptionHandler(AccountRefusal::class)
    fun refused(e: AccountRefusal): ResponseEntity<RefusalResponse> = ResponseEntity.status(e.status).body(RefusalResponse(e.message, e.code))
}
