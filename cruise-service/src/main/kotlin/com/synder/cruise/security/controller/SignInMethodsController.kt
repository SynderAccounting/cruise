package com.synder.cruise.security.controller

import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.dto.SignInLinkResponse
import com.synder.cruise.security.dto.SignInMethodsResponse
import com.synder.cruise.security.service.SignInMethodsService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/** The signed-in person's own ways into their account: My Profile → Sign-in methods. */
@RestController
@RequestMapping("/api/auth/sign-in-methods")
class SignInMethodsController(
    private val signInMethodsService: SignInMethodsService,
) {
    @GetMapping
    fun list(authentication: Authentication): SignInMethodsResponse = signInMethodsService.of(authentication.name)

    /** Starts Link: the browser goes to the answered path, its cookie set by this response. */
    @PostMapping("/{provider}/link")
    fun link(
        @PathVariable provider: String,
        authentication: Authentication,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): SignInLinkResponse = SignInLinkResponse(signInMethodsService.startLink(authentication.name, providerOf(provider), request, response))

    @DeleteMapping("/{provider}")
    fun unlink(
        @PathVariable provider: String,
        authentication: Authentication,
    ): ResponseEntity<Void> {
        signInMethodsService.unlink(authentication.name, providerOf(provider))
        return ResponseEntity.noContent().build()
    }

    private fun providerOf(value: String): SignInProvider =
        SignInProvider.ofPath(value) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No sign-in service called $value")
}
