package com.synder.cruise.security.service

import com.synder.cruise.security.Caller
import com.synder.cruise.security.LinkIntent
import com.synder.cruise.security.SignInIntents
import com.synder.cruise.security.SignInProviders
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.dto.SignInMethodResponse
import com.synder.cruise.security.dto.SignInMethodsResponse
import com.synder.cruise.security.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * My Profile's Sign-in methods: how a person can get into their account — a password, Google, and each service
 * linked — with Link and Unlink for GitHub and Atlassian. Google signs in by the address it vouches for, so it is shown
 * (linked once the person has signed in with it) and never unlinked. The last way into an account is never unlinked.
 */
@Service
class SignInMethodsService(
    private val users: UserRepository,
    private val userIdentitiesService: UserIdentitiesService,
    private val providers: SignInProviders,
    private val intents: SignInIntents,
) {
    /** The ways into [email]'s account: every service set up now, and any other the account is still linked to. */
    fun of(email: String): SignInMethodsResponse {
        val user = account(email)
        val rows = userIdentitiesService.of(user.id!!).associateBy { it.provider }
        val shown = SignInProvider.entries.filter { providers.isAvailable(it) || it in rows }
        return SignInMethodsResponse(hasPassword = user.password != null, methods = shown.map { method(user, rows, it) })
    }

    /**
     * Starts linking [provider] to [email]'s account: a one-time code for the service's sign-in, whose nonce goes into the
     * browser's cookie (both are needed: [SignInIntents]). Answers the path the browser goes to, on the API's host.
     */
    fun startLink(
        email: String,
        provider: SignInProvider,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): String {
        Caller.refuseDemo()
        if (provider == SignInProvider.GOOGLE) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Google signs in with your address itself: nothing to link")
        }
        if (!providers.isAvailable(provider)) throw ResponseStatusException(HttpStatus.NOT_FOUND, "${provider.title} sign-in isn't set up here")
        val user = account(email)
        if (user.emailVerifiedAt == null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Confirm your email address first, then link ${provider.title}")
        }
        val version = users.findCredentialsVersionById(user.id!!) ?: user.credentialsVersion
        val issued = intents.links.issue(LinkIntent(user.id!!, provider, version))
        intents.setLinkCookie(request, response, issued.nonce)
        return "/oauth2/authorization/${provider.registrationId}?${SignInIntents.LINK_PARAMETER}=${issued.value}"
    }

    /** Unlinks [provider] from [email]'s account, unless it is Google, not linked, or the last way in. */
    fun unlink(
        email: String,
        provider: SignInProvider,
    ) {
        Caller.refuseDemo()
        if (provider == SignInProvider.GOOGLE) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Google signs in with your address itself: it can't be unlinked")
        }
        val user = account(email)
        val rows = userIdentitiesService.of(user.id!!).associateBy { it.provider }
        if (provider !in rows) throw ResponseStatusException(HttpStatus.NOT_FOUND, "${provider.title} isn't linked to your account")
        if (!otherWayIn(user, rows.keys, provider)) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "${provider.title} is your only way to sign in. Set a password first (Forgot password? on the sign-in page) or link another service.",
            )
        }
        userIdentitiesService.unlink(user.id!!, provider)
        logger.info { "$email unlinked ${provider.title}" }
    }

    private fun method(
        user: User,
        rows: Map<SignInProvider, UserIdentity>,
        provider: SignInProvider,
    ): SignInMethodResponse {
        val row = rows[provider]
        val google = provider == SignInProvider.GOOGLE
        val linked = row != null || (google && user.authProvider == AuthProvider.GOOGLE)
        return SignInMethodResponse(
            provider = provider.name,
            linked = linked,
            name = row?.name ?: user.email.takeIf { google && linked },
            linkedAt = row?.linkedAt,
            lastUsedAt = row?.lastUsedAt,
            canUnlink = !google && row != null && otherWayIn(user, rows.keys, provider),
        )
    }

    /** Whether [user] keeps a way in without [provider]: a password, Google, or another service linked. */
    private fun otherWayIn(
        user: User,
        linked: Set<SignInProvider>,
        provider: SignInProvider,
    ): Boolean = user.password != null || user.authProvider == AuthProvider.GOOGLE || linked.any { it != provider }

    private fun account(email: String): User = users.findByEmail(email) ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in again")
}
