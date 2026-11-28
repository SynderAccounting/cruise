package com.synder.cruise.security.jwt

import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.GoogleAuthority
import com.synder.cruise.security.RequestAuthentication
import com.synder.cruise.security.SessionCredentials
import com.synder.cruise.security.isInfrastructureFailure
import com.synder.cruise.security.writeApiError
import com.synder.cruise.security.writeServiceUnavailable
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantAuthorities
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantGrant
import com.synder.cruise.tenancy.service.TenantRefusal
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Authenticates a request as the user its bearer access token names, else as the portal user of the sign-in its HTTP
 * session holds ([sessionUser]). Either way the user must still exist and be enabled ([AccessTokenAuthenticator]) and
 * gets the roles they hold now, so a disabled user's browser keeps nothing its sign-in once gave it. Portal downloads
 * carry the token too: a session dies with a restart or after 30 idle minutes.
 *
 * A person's request then runs in one tenant ([TenantContext]) as [TenantAccessService] decides: the project named by
 * [PROJECT_HEADER] (or [PROJECT_PARAMETER]) within the organization named by [ORG_HEADER] (or [ORG_PARAMETER]), else
 * [TenantAccessService]'s fallback. A project or organization they cannot reach, or an ambiguous key, is refused 403 with the
 * reason's code and goes no further, except on `/api/auth/`, which falls back instead so a stale page cannot lock a
 * person out. Unauthenticated requests and [SIGN_IN_PATHS] run with no tenant.
 *
 * Runs as nobody ([TenantContext.runAsNobody], platform roles only): `/api/admin/`; a person in no organization, who
 * reaches only [NOBODY_REACHES] and elsewhere gets 403 `NOT_A_MEMBER` before any endpoint runs or anything is audited;
 * and `/api/auth/` or [ANY_ORGANIZATION_PATHS] while the request's organization is not active.
 *
 * When the database is unavailable ([isInfrastructureFailure]) an API request gets 503: a 401 would hide the outage from
 * 5xx monitoring, force a token refresh and could make the CLI drop its login. Any other check failure leaves the
 * request unauthenticated (fail shut). The decision is the request's alone ([RequestAuthentication]): the session's
 * context is read, never written. The agent API's filter must run after this one, or an agent's authentication would
 * read here as nobody's sign-in and be cleared.
 */
@Component
class JwtAuthenticationFilter(
    private val accessTokens: AccessTokenAuthenticator,
    private val tenantAccessService: TenantAccessService,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val googleAuthority: GoogleAuthority,
) : OncePerRequestFilter() {
    private val contexts = SecurityContextHolder.getContextHolderStrategy()

    private val requests = RequestAuthentication(contexts)

    // `logger` is GenericFilterBean's commons-logging Log: it takes the message itself, so never hand it a Kotlin lambda.
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val decision =
            try {
                decide(request)
            } catch (ex: Exception) {
                if (isInfrastructureFailure(ex) && request.requestURI.startsWith(API_PATHS)) {
                    logger.warn("Could not check the request's user: the database is unavailable, so the API answers 503: ${ex.message}", ex)
                    Decision.Unknown
                } else {
                    // Fail shut: a user who could not be checked may not come in, whatever sign-in the session holds.
                    logger.warn("Could not check the request's user, so it goes on unauthenticated: ${ex.message}", ex)
                    Decision.Nobody
                }
            }
        when (decision) {
            Decision.Unknown -> {
                requests.refuse()
                response.writeServiceUnavailable()
            }

            Decision.Nobody -> {
                requests.refuse()
                // Explicitly no tenant, whatever a pooled thread was left with.
                TenantContext.run(null) { filterChain.doFilter(request, response) }
            }

            is Decision.Refused -> {
                requests.refuse()
                response.writeApiError(HttpStatus.FORBIDDEN, decision.refusal.message, decision.refusal.code)
            }

            is Decision.Person -> {
                decision.authentication.details = WebAuthenticationDetailsSource().buildDetails(request)
                requests.authenticate(decision.authentication, request, response)
                if (decision.asNobody) {
                    TenantContext.runAsNobody { filterChain.doFilter(request, response) }
                } else {
                    TenantContext.run(decision.tenant) { filterChain.doFilter(request, response) }
                }
            }
        }
    }

    /** Who a request is; [Unknown] when the database was unavailable while checking an API request. */
    private sealed interface Decision {
        data object Nobody : Decision

        data object Unknown : Decision

        data class Refused(
            val refusal: TenantRefusal,
        ) : Decision

        data class Person(
            val authentication: UsernamePasswordAuthenticationToken,
            val tenant: Tenant?,
            /** No tenant, by choice ([TenantContext.runAsNobody]). */
            val asNobody: Boolean = false,
        ) : Decision
    }

    private fun decide(request: HttpServletRequest): Decision {
        // Signing in needs nobody: a stale token or cookie (even someone else's) is neither looked at nor refused.
        if (request.requestURI in SIGN_IN_PATHS) return Decision.Nobody
        val authorization = request.getHeader(HttpHeaders.AUTHORIZATION)
        val email = accessTokens.emailOf(authorization)
        val user =
            when {
                email != null -> tokenUser(email, authorization)
                TOKEN_ONLY_PATHS.matches(request) -> null
                else -> sessionUser(request)
            } ?: return Decision.Nobody
        // Platform administration answers to platform roles alone, whatever the administrator's organization or its state.
        if (ADMIN_PATHS.matches(request)) return asNobody(user)
        val asksWhoTheyAre = AUTH_PATHS.matches(request)
        return when (val access = access(user.username, request, asksWhoTheyAre)) {
            is AccessDecision.Refused ->
                if (access.refusal.code == TenantRefusal.ORG_NOT_ACTIVE && (asksWhoTheyAre || ANY_ORGANIZATION_PATHS.any { it.matches(request) })) {
                    asNobody(user)
                } else {
                    Decision.Refused(access.refusal)
                }
            is AccessDecision.Granted ->
                when {
                    access.grant.member -> Decision.Person(TenantAuthorities.authentication(user, access.grant), access.grant.tenant)
                    reachedByNobody(request) -> asNobody(user)
                    else -> Decision.Refused(TenantRefusal.NOT_IN_ANY_ORGANIZATION)
                }
        }
    }

    /**
     * Whether a person in no organization may make [request]: [NOBODY_REACHES], or anything outside the API (Google's sign-in
     * hops, the WebSocket handshake, whose frames its interceptor checks), which is not the API's to refuse.
     */
    private fun reachedByNobody(request: HttpServletRequest): Boolean = !API.matches(request) || NOBODY_REACHES.any { it.matches(request) }

    private fun asNobody(user: UserDetails): Decision =
        Decision.Person(TenantAuthorities.authentication(user, TenantGrant.NOBODY), null, asNobody = true)

    /**
     * What [email]'s [request] may run as. Asking who one is ([asksWhoTheyAre]) is answered whatever a stale page still
     * names: a project or organization they cannot reach now, or a key now ambiguous, gives way to where a request naming
     * neither runs. An organization that is not active stays refused here; [decide] answers that as nobody.
     */
    private fun access(
        email: String,
        request: HttpServletRequest,
        asksWhoTheyAre: Boolean,
    ): AccessDecision {
        val project = requestedProject(request)
        val org = requestedOrg(request)
        val access = if (org == null) tenantAccessService.decide(email, project) else tenantAccessService.decide(email, project, org)
        val stale = access is AccessDecision.Refused && access.refusal.code in STALE_PROJECT
        return if (stale && asksWhoTheyAre) tenantAccessService.decide(email, null) else access
    }

    private fun requestedProject(request: HttpServletRequest): String? = named(request, PROJECT_HEADER, PROJECT_PARAMETER)

    private fun requestedOrg(request: HttpServletRequest): String? = named(request, ORG_HEADER, ORG_PARAMETER)

    private fun named(
        request: HttpServletRequest,
        header: String,
        parameter: String,
    ): String? =
        (request.getHeader(header) ?: queryParameter(request.queryString, parameter))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /**
     * An access token outlives a change to its user by up to an hour, so a user disabled since, or a token made before their
     * credentials changed (a password reset), is refused now: the request goes on unauthenticated, whatever the session holds.
     */
    private fun tokenUser(
        email: String,
        authorization: String?,
    ): UserDetails? {
        val user = accessTokens.userOf(authorization)
        if (user == null) logger.debug("Access token of $email refused: unknown or disabled user, or made before the credentials changed")
        return user
    }

    /**
     * The portal user of the sign-in [request]'s session holds, Google's or a portal user's. Any other principal (an agent's,
     * say) is nobody's sign-in. A Google sign-in counts only while [googleSignInStands], and any sign-in only while the
     * credentials version the session recorded is still the account's ([SessionCredentials]).
     */
    private fun sessionUser(request: HttpServletRequest): UserDetails? {
        val principal = contexts.context.authentication?.principal ?: return null
        val email =
            when (principal) {
                is OidcUser -> principal.email?.takeIf { googleSignInStands(principal, it) }
                is UserDetails -> principal.username
                else -> null
            }
        val user = email?.let(accessTokens::enabledUser)?.takeIf { SessionCredentials.stand(request, it) }
        if (user == null) logger.debug("Session of ${email ?: "a ${principal.javaClass.simpleName} principal"} refused")
        return user
    }

    /**
     * Spring stores Google's sign-in in the session before the portal's handler decides, even one the handler refuses, so it
     * is held to the handler's rules again: [GoogleAuthority] vouches for the address and `ALLOWED_EMAIL_DOMAINS` (the
     * emergency brake) still lets it in.
     */
    private fun googleSignInStands(
        principal: OidcUser,
        email: String,
    ): Boolean = googleAuthority.vouches(principal) && allowedEmailDomains.allows(email)

    companion object {
        /** Names the request's project, by id or key. */
        const val PROJECT_HEADER = "X-Cruise-Project"

        /**
         * [PROJECT_HEADER] for a plain link (a download), which cannot carry a header. Its own name so it never shadows an
         * endpoint's parameter: the Jira statuses endpoint takes a Jira key as `project`.
         */
        const val PROJECT_PARAMETER = "cruiseProject"

        /** Names the organization, among the person's own, by id or slug in any case; a named project is looked for there alone. */
        const val ORG_HEADER = "X-Cruise-Org"

        /** [ORG_HEADER] for a plain link, as [PROJECT_PARAMETER]. */
        const val ORG_PARAMETER = "cruiseOrg"

        /**
         * Every path matcher here matches as `SecurityConfiguration` does, a PathPattern on the decoded path, so a spelling with
         * an encoded letter cannot slip past.
         */
        private val AUTH_PATHS = PathPatternRequestMatcher.withDefaults().matcher("/api/auth/**")

        /** Platform administration (platform ADMINs only): every request runs as nobody, `/api/admin` itself included. */
        private val ADMIN_PATHS = PathPatternRequestMatcher.withDefaults().matcher("/api/admin/**")

        /** Authenticated by an access token alone, never the session: a CLI code is made from the CLI page's own sign-in token. */
        private val TOKEN_ONLY_PATHS = PathPatternRequestMatcher.withDefaults().matcher("/api/auth/cli-code")

        private val API = PathPatternRequestMatcher.withDefaults().matcher("/api/**")

        /**
         * The API a person in no organization reaches: `/api/auth/`, their own account (profile, tokens, last project), the server
         * version (`cruise whoami`), the agent API (whose filter checks the agent's token), making an organization, and accepting
         * or declining an invitation (those two requests only). Account endpoints are listed one by one, not by their shared
         * `/api/users/me/` prefix, so a future endpoint there stays closed to nobody until someone decides otherwise.
         */
        internal val NOBODY_REACHES: List<RequestMatcher> =
            listOf(
                PathPatternRequestMatcher.withDefaults().matcher("/api/auth/**"),
                PathPatternRequestMatcher.withDefaults().matcher("/api/users/me/profile/**"),
                PathPatternRequestMatcher.withDefaults().matcher("/api/users/me/tokens/**"),
                PathPatternRequestMatcher.withDefaults().matcher("/api/users/me/last-project"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/system/info"),
                PathPatternRequestMatcher.withDefaults().matcher("/api/agent/**"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/organizations"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/invitations/accept"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/invitations/decline"),
            )

        /**
         * Membership actions that run as nobody when the request's organization is not active, so a member whose every
         * organization is suspended may still join or make another. Each audits in the organization it is about.
         */
        private val ANY_ORGANIZATION_PATHS: List<RequestMatcher> =
            listOf(
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/organizations"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/invitations/accept"),
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/invitations/decline"),
            )

        /** Refusals of a project or an organization a stale page still names, which asking who one is gets past. */
        private val STALE_PROJECT =
            setOf(
                TenantRefusal.NO_PROJECT_ACCESS,
                TenantRefusal.NOT_A_MEMBER,
                TenantRefusal.NO_ORGANIZATION_ACCESS,
                TenantRefusal.AMBIGUOUS_PROJECT,
            )

        /** The API, which answers in its JSON error shape. */
        private const val API_PATHS = "/api/"

        /**
         * Endpoints anybody may call (`SecurityConfiguration`): sign-in, sign-up and its mailed links, the first administrator,
         * an invitation's preview by its token. They run with no tenant, whatever token or session the request carries.
         */
        internal val SIGN_IN_PATHS =
            setOf(
                "/api/auth/login",
                "/api/auth/refresh",
                "/api/auth/logout",
                "/api/auth/options",
                "/api/auth/oauth2/exchange",
                "/api/auth/sign-in/confirm",
                "/api/auth/signup",
                "/api/auth/email/resend",
                "/api/auth/email/verify",
                "/api/auth/password/forgot",
                "/api/auth/password/reset",
                "/api/auth/first-admin",
                "/api/invitations/preview",
            )

        /**
         * [name]'s value in a raw query string. Never `getParameter`, which would also consume a form body Slack's endpoint must
         * find unread. Invalid percent-encoding is kept as sent, so it is refused as an unknown project instead of failing the check.
         */
        internal fun queryParameter(
            query: String?,
            name: String,
        ): String? =
            query?.split('&')?.firstNotNullOfOrNull { part ->
                val pair = part.split('=', limit = 2)
                if (pair[0] == name) pair.getOrNull(1)?.let(::decoded) else null
            }

        private fun decoded(value: String): String =
            try {
                URLDecoder.decode(value, StandardCharsets.UTF_8)
            } catch (e: IllegalArgumentException) {
                value
            }
    }
}
