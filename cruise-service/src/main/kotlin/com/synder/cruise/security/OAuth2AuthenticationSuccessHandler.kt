package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.AuthResponse
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.LastSeen
import com.synder.cruise.security.service.RefreshSessionsService
import com.synder.cruise.security.service.SignInAccounts
import com.synder.cruise.security.service.UserIdentitiesService
import com.synder.cruise.tenancy.AddressProof
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.stereotype.Component

/** Not `logger`: Spring's inherited commons-logging `logger` would be found first, and it logs a Kotlin lambda as the lambda. */
private val log = KotlinLogging.logger {}

/**
 * What a Google sign-in comes to: the account of its address, found or made, signed in through a one-time code
 * ([PendingAuthCodes]) the browser or the CLI's loopback exchanges for the portal's tokens.
 *
 * Refusals, in order, each a redirect to the sign-in page with its reason: no address (`no_email`); an address Google has
 * not verified (`unverified`), refused before anything is looked up so it neither signs in nor takes an account over; one
 * Google is not authoritative for (`google_not_authoritative`, [GoogleAuthority]); one outside `ALLOWED_EMAIL_DOMAINS`
 * (`domain_not_allowed`); a new address while sign-up is CLOSED, unless a company domain admits it or it has an open
 * invitation, which only the proven address's owner learns of (`signup_closed`); a disabled account (`disabled`).
 *
 * Spring has already saved the sign-in into the session, so every refusal and every portal-side failure undoes it first
 * ([SecurityContexts.forget]): a refused sign-in's cookie authenticates nothing. A failure redirects with `sign_in_failed`,
 * never to the container's error page, whose dispatch would meet the chain signed out and go back to Google.
 *
 * An account whose address was never confirmed (made with a password by "Add person" or by the sign-up form) is taken over
 * by the address's owner here (the pre-hijack rule): the password is cleared and the credentials version changed, ending
 * every earlier token and session, and the address is confirmed. The session records the credentials version and stands
 * only while it is still the account's ([SessionCredentials]). GitHub's and Atlassian's sign-ins come here too
 * ([serviceSignIn]).
 */
@Component
class OAuth2AuthenticationSuccessHandler(
    private val userRepository: UserRepository,
    private val jwtTokenProvider: JwtTokenProvider,
    @Value("\${app.frontend-url:http://localhost:5173}")
    private val frontendUrl: String,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val pendingCodes: PendingAuthCodes,
    private val securityContexts: SecurityContexts,
    private val googleAuthority: GoogleAuthority,
    private val accounts: SignInAccounts,
    private val userIdentitiesService: UserIdentitiesService,
    private val providerSignIn: ProviderSignIn,
    private val intents: SignInIntents,
    private val lastSeen: LastSeen,
    private val refreshSessionsService: RefreshSessionsService,
) : SimpleUrlAuthenticationSuccessHandler() {
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val provider = providerOf(authentication)
        try {
            if (provider ==
                SignInProvider.GOOGLE
            ) {
                signIn(request, response, authentication)
            } else {
                serviceSignIn(request, response, authentication, provider)
            }
        } catch (e: Exception) {
            failed(request, response, authentication, e, provider)
        }
    }

    /**
     * A GitHub or Atlassian sign-in, decided by [ProviderSignIn]; a refusal names the service. The session Spring saved it into
     * is ended at once whatever the outcome: only the portal's tokens sign the person in. One started from Link in My Profile
     * (its `?link=` code in the session) links the service account to the person's own account and signs nobody in.
     */
    private fun serviceSignIn(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
        provider: SignInProvider,
    ) {
        val linkCode = intents.takeLinkCode(request, provider.registrationId)
        val linkNonce = intents.linkNonce(request)
        val profile = ProviderProfile.of(provider, authentication.principal as OAuth2User)
        securityContexts.forget(request, response)
        if (linkCode != null) {
            intents.clearLinkCookie(request, response)
            val intent = intents.links.redeem(linkCode, linkNonce)
            val error = if (intent == null) ProviderSignIn.LINK_EXPIRED else providerSignIn.link(intent, profile)
            response.sendRedirect(signInMethodsUrl(provider, error))
            return
        }
        when (val outcome = providerSignIn.signIn(profile, request.remoteAddr)) {
            is ProviderSignIn.Outcome.SignedIn -> {
                val code = codeFor(outcome.user, request, response)
                log.info { "${provider.title} OAuth2 login: ${outcome.user.email} → code issued" }
                response.sendRedirect("$frontendUrl/oauth2/callback?code=$code")
            }

            is ProviderSignIn.Outcome.CheckEmail -> {
                intents.setConfirmationCookie(request, response, outcome.nonce)
                response.sendRedirect("$frontendUrl/login?check_email=${provider.registrationId}&to=${encoded(outcome.maskedEmail)}")
            }

            is ProviderSignIn.Outcome.Refused -> {
                log.warn { "${provider.title} OAuth2 login refused: ${outcome.reason}" }
                refuse(request, response, outcome.reason, provider)
            }
        }
    }

    private fun signInMethodsUrl(
        provider: SignInProvider,
        error: String?,
    ): String = "$frontendUrl/?signInMethods=${provider.registrationId}" + (error?.let { "&linkError=$it" } ?: "")

    /**
     * The one-time code for [user]'s tokens at the account's current credentials version, exchanged at
     * `/api/auth/oauth2/exchange`. Its other half is the cookie set on [response], so the code opens nothing in another browser.
     */
    fun codeFor(
        user: User,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): String {
        // Both tokens name the account as stored; the service may spell the address in another case.
        val version = credentialsVersion(user)
        val accessToken = jwtTokenProvider.generateAccessToken(user.email, version)
        val refreshToken = refreshSessionsService.signIn(user.email, version)
        lastSeen.stamp(user.email)
        val issued = pendingCodes.issue(AuthResponse(accessToken = accessToken, refreshToken = refreshToken))
        intents.setCodeCookie(request, response, issued.nonce)
        return issued.value
    }

    private fun signIn(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val oidcUser = authentication.principal as OidcUser
        val email = oidcUser.email ?: return refuse(request, response, "no_email")

        // Before anything is looked up: an address Google has not verified signs into no account and takes none over.
        if (oidcUser.emailVerified != true) {
            log.warn { "Google OAuth2 login refused: Google has not verified $email" }
            return refuse(request, response, "unverified")
        }

        // Nor where Google is not authoritative for the address: into an existing account, a new one or the pre-hijack rule.
        if (!googleAuthority.vouches(oidcUser)) {
            log.warn { "Google OAuth2 login refused: Google does not vouch for $email (no Workspace, no consumer domain)" }
            return refuse(request, response, "google_not_authoritative")
        }

        // The same domains the password sign-in lets in.
        if (!allowedEmailDomains.allows(email)) {
            log.warn { "Google OAuth2 login rejected: $email (${allowedEmailDomains.refusal()})" }
            return refuse(request, response, "domain_not_allowed")
        }

        val proof = AddressProof.Google(hostedDomain = oidcUser.idToken.getClaimAsString(GoogleAuthority.HOSTED_DOMAIN))
        val user =
            accounts.existing(email)
                ?: accounts.create(email, oidcUser.givenName, oidcUser.familyName, AuthProvider.GOOGLE, proof)
                ?: return refuse(request, response, "signup_closed")
        if (!user.enabled) return refuse(request, response, "disabled")
        val subject = oidcUser.subject
        // Bound to the Google account (`sub`) of its first Google sign-in, not whichever holds the address now: an address a
        // Workspace gave to somebody else opens nothing of the previous owner's. A password reset (the mailbox's proof) lets the
        // next Google sign-in bind afresh.
        val known = user.id?.let(userIdentitiesService::googleSubjectOf)
        if (known != null && subject != null && known != subject) {
            log.warn { "Google OAuth2 login refused: $email is now another Google account than the one that signs in to it" }
            return refuse(request, response, "google_account_changed")
        }
        accounts.confirmAddress(user, "Google")
        if (user.id != null && subject != null) userIdentitiesService.recordGoogle(user.id!!, subject, user.email)

        // The session stands only while the account's credentials version is this one; the take-over above changes it.
        SessionCredentials.record(request, credentialsVersion(user))
        val code = codeFor(user, request, response)

        log.info { "Google OAuth2 login: $email → code issued" }

        response.sendRedirect("$frontendUrl/oauth2/callback?code=$code")
    }

    /**
     * The tokens behind [code], redeemed once: a browser's code needs the cookie of the browser that signed in, the CLI's must
     * come from a caller that is not a web page. The cookie is ended either way.
     */
    fun exchangeCode(
        code: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): AuthResponse? {
        val nonce = intents.codeNonce(request)
        if (nonce != null) intents.clearCodeCookie(request, response)
        return pendingCodes.redeem(code, nonce, fromPage = isFromPage(request))
    }

    /**
     * A browser names the page's origin on every POST and sends `Sec-Fetch-Site` on a fetch, and a page's script can neither
     * set nor remove them. The CLI, like any other client, sends neither.
     */
    private fun isFromPage(request: HttpServletRequest): Boolean =
        request.getHeader(HttpHeaders.ORIGIN) != null || request.getHeader(SEC_FETCH_SITE) != null

    /** [user]'s credentials version as it is in the database now. */
    private fun credentialsVersion(user: User): Int = user.id?.let(userRepository::findCredentialsVersionById) ?: user.credentialsVersion

    /**
     * A sign-in stopped on the portal's side: undone as a refusal is, and sent to the sign-in page. A committed response takes
     * no redirect, so the failure is rethrown, the sign-in undone all the same.
     */
    private fun failed(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
        failure: Exception,
        provider: SignInProvider,
    ) {
        securityContexts.forget(request, response)
        if (response.isCommitted) throw failure
        if (provider == SignInProvider.GOOGLE) {
            log.error(failure) { "Google OAuth2 login of ${(authentication.principal as? OidcUser)?.email} failed: its session is ended" }
        } else {
            log.error(failure) { "${provider.title} OAuth2 login of ${(authentication.principal as? OAuth2User)?.name} failed: its session is ended" }
        }
        response.sendRedirect("$frontendUrl/login?error=$SIGN_IN_FAILED" + providerParameter(provider))
    }

    private fun refuse(
        request: HttpServletRequest,
        response: HttpServletResponse,
        reason: String,
        provider: SignInProvider = SignInProvider.GOOGLE,
    ) {
        securityContexts.forget(request, response)
        response.sendRedirect("$frontendUrl/login?error=$reason" + providerParameter(provider))
    }

    /** `&provider=github` for the sign-in page to name the service; nothing for Google, the page's word when none is named. */
    private fun providerParameter(provider: SignInProvider): String =
        if (provider == SignInProvider.GOOGLE) "" else "&provider=${provider.registrationId}"

    private fun encoded(text: String): String = URLEncoder.encode(text, StandardCharsets.UTF_8)

    private companion object {
        const val SIGN_IN_FAILED = "sign_in_failed"

        /** The header a browser adds to a page's fetch, saying where it came from: no script can set it. */
        const val SEC_FETCH_SITE = "Sec-Fetch-Site"

        /** The service of a sign-in by its client registration; Google when none matches. */
        fun providerOf(authentication: Authentication): SignInProvider =
            SignInProvider.ofRegistration((authentication as? OAuth2AuthenticationToken)?.authorizedClientRegistrationId)
                ?: SignInProvider.GOOGLE
    }
}
