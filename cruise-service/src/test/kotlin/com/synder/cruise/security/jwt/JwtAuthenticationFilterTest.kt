package com.synder.cruise.security.jwt

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.GoogleAuthority
import com.synder.cruise.security.SessionCredentials
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.googleSignInOf
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AppUserDetailsService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantGrant
import com.synder.cruise.tenancy.service.TenantRefusal
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.nullable
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.lenient
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.QueryTimeoutException
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.transaction.CannotCreateTransactionException

/**
 * Who a request is authenticated as. An access token outlives a change to its user — it is valid for an hour — so the
 * user is read on every request, and a user who has been disabled since the token was issued is nobody. A browser's
 * request carries its HTTP session as well, which holds what Google sign-in stored there; a link the browser opens by
 * itself, with no token, is authenticated by nothing else. That session is held to the same rule, and is only ever read:
 * whoever the filter authenticates, it authenticates for the request alone, in a context of the request's own.
 */
@ExtendWith(MockitoExtension::class)
class JwtAuthenticationFilterTest {
    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var tenantAccessService: TenantAccessService

    @Mock lateinit var settings: DeliverySettingsResolver

    private val tokens = JwtTokenProvider("test-jwt-secret-must-be-at-least-256-bits-long-for-hs256-padding-padding", 900_000, 604_800_000)

    private val email = "kate@acme.example"

    /** ALLOWED_EMAIL_DOMAINS as it is set by default. */
    private val acmeOnly = AllowedEmailDomains(domains = "acme.example")

    /** The response of the last request [filter] ran. */
    private var response = MockHttpServletResponse()

    /** By default everyone is a member of the seed organization who works in the seed project as a DEVELOPER. */
    @BeforeEach
    fun everyoneIsADeveloperInTheSeedProject() = answers(AccessDecision.Granted(TenantGrant(TestTenancy.SEED, setOf(Roles.DEVELOPER), member = true)))

    /** Google's consumer domains as seeded. Lenient: only a sign-in from no Workspace asks. */
    @BeforeEach
    fun consumerDomainsAsSeeded() {
        lenient().`when`(settings.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")).thenReturn("""["gmail.com", "googlemail.com"]""")
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    /** The browser's HTTP session the next request comes with, once [sessionHolds] has made one. */
    private var session: MockHttpSession? = null

    /** [TenantAccessService] answers [decision] for anybody and any project. Lenient: a request whose user is refused never asks. */
    private fun answers(decision: AccessDecision) {
        lenient().`when`(tenantAccessService.decide(anyString(), nullable(String::class.java))).thenReturn(decision)
    }

    private fun user(
        enabled: Boolean,
        roles: Set<String> = setOf(Roles.DEVELOPER),
    ) {
        `when`(userRepository.findByEmail(email))
            .thenReturn(User(email = email, enabled = enabled, roles = roles.map { Role(name = it) }.toMutableSet()))
    }

    /**
     * Runs the filter on a [method] request to [path] carrying [token], or none, and naming [project] in its header, or none,
     * into [chain]; returns the chain, which records whether the request went on.
     */
    private fun filter(
        token: String?,
        path: String = "/api/delivery/page",
        project: String? = null,
        chain: MockFilterChain = MockFilterChain(),
        method: String = "GET",
    ): MockFilterChain {
        val request =
            MockHttpServletRequest(method, path).apply {
                token?.let { addHeader("Authorization", "Bearer $it") }
                project?.let { addHeader(JwtAuthenticationFilter.PROJECT_HEADER, it) }
                this@JwtAuthenticationFilterTest.session?.let(::setSession)
            }
        response = MockHttpServletResponse()
        JwtAuthenticationFilter(
            AccessTokenAuthenticator(tokens, AppUserDetailsService(userRepository)),
            tenantAccessService,
            acmeOnly,
            GoogleAuthority(settings),
        ).doFilter(request, response, chain)
        return chain
    }

    /** A chain whose endpoint records that it was reached, and the tenant it ran in. */
    private class Endpoint {
        var reached = false
        var tenant: Tenant? = null
        var nobody = false
        val chain =
            MockFilterChain(
                object : HttpServlet() {
                    override fun service(
                        req: HttpServletRequest,
                        res: HttpServletResponse,
                    ) {
                        reached = true
                        tenant = TenantContext.get()
                        nobody = TenantContext.isNobody()
                    }
                },
            )
    }

    /**
     * The request's security context as Spring loads it from the browser's HTTP session: the session's own object, holding
     * [authentication] — the session recording the credentials version its sign-in was made at, [credentialsVersion] (the
     * mocked accounts' 0; null: none).
     */
    private fun sessionHolds(
        authentication: Authentication,
        credentialsVersion: Int? = 0,
    ): SecurityContext {
        session = MockHttpSession().apply { credentialsVersion?.let { setAttribute(SessionCredentials.ATTRIBUTE, it) } }
        return SecurityContextImpl(authentication).also(SecurityContextHolder::setContext)
    }

    /**
     * A portal user's authentication as a session may hold it: this filter used to set the token's user on the context
     * loaded from the session, and so wrote them into it.
     */
    private fun portalUserAuthentication(): Authentication {
        val userDetails = AppUserDetailsService(userRepository).loadUserByUsername(email)
        return UsernamePasswordAuthenticationToken.authenticated(userDetails, null, userDetails.authorities)
    }

    /**
     * What Google sign-in stores in the session for [signedIn], before the portal's own success handler has a say: an address
     * Google says is [verified] (null: it says nothing), from the Google Workspace of [hostedDomain] — the company's by default.
     */
    private fun googleSignIn(
        signedIn: String,
        verified: Boolean? = true,
        hostedDomain: String? = "acme.example",
    ): Authentication = googleSignInOf(signedIn, verified, hostedDomain)

    private fun authenticated(): Authentication? = SecurityContextHolder.getContext().authentication

    @Test
    fun `an enabled user's access token authenticates the request as that user with their roles`() {
        user(enabled = true)

        val chain = filter(tokens.generateAccessToken(email))

        val auth = authenticated()
        assertEquals(email, auth?.name)
        assertEquals(listOf("ROLE_DEVELOPER"), auth?.authorities?.map { it.authority })
        assertNotNull(chain.request, "the request goes on")
    }

    @Test
    fun `a disabled user's access token authenticates nothing, so the API answers 401`() {
        user(enabled = false)

        val chain = filter(tokens.generateAccessToken(email))

        assertNull(authenticated())
        assertNotNull(chain.request, "the request goes on, unauthenticated, for the entry point to refuse")
    }

    /** A password reset signs every other session out: their access tokens open nothing from then on. */
    @Test
    fun `an access token made before the user's credentials changed authenticates nothing, so the API answers 401`() {
        `when`(userRepository.findByEmail(email)).thenReturn(User(email = email, credentialsVersion = 1))

        val chain = filter(tokens.generateAccessToken(email))

        assertNull(authenticated())
        assertNotNull(chain.request, "the request goes on, unauthenticated, for the entry point to refuse")
    }

    @Test
    fun `what the browser's session holds does not stand in for a disabled user's token`() {
        user(enabled = true)
        sessionHolds(portalUserAuthentication())
        user(enabled = false)

        filter(tokens.generateAccessToken(email))

        assertNull(authenticated())
    }

    @Test
    fun `a disabled user's session no longer authenticates a request without a token`() {
        user(enabled = true)
        sessionHolds(portalUserAuthentication())
        user(enabled = false)

        val chain = filter(null)

        assertNull(authenticated())
        assertNotNull(chain.request)
    }

    @Test
    fun `an enabled user's session still authenticates a request without a token, as that user with their roles`() {
        user(enabled = true)
        sessionHolds(portalUserAuthentication())

        filter(null)

        assertEquals(email, authenticated()?.name)
        assertEquals(listOf("ROLE_DEVELOPER"), authenticated()?.authorities?.map { it.authority })
    }

    /**
     * The portal refuses a Google sign-in that has no account to sign into and makes none (sign-up closed, say). Its session
     * — Google vouches for the address, and the domains let it in — still reaches no account: the lookup finds none.
     */
    @Test
    fun `a session left by a Google sign-in the portal refused authenticates nothing`() {
        `when`(userRepository.findByEmail("nobody-here@acme.example")).thenReturn(null)
        sessionHolds(googleSignIn("nobody-here@acme.example"))

        filter(null)

        assertNull(authenticated())
    }

    /**
     * Spring keeps Google's sign-in in the session before the portal's handler has a say, refusals
     * included. A sign-in of an address Google has not verified is nobody's, its address's account enabled or not.
     */
    @Test
    fun `a session's Google sign-in of an address Google has not verified authenticates nothing`() {
        lenient().`when`(userRepository.findByEmail(email)).thenReturn(User(email = email, enabled = true))

        for (verified in listOf(false, null)) {
            sessionHolds(googleSignIn(email, verified = verified))

            val chain = filter(null)

            assertNull(authenticated(), "email_verified: $verified")
            assertNotNull(chain.request)
        }
    }

    /**
     * Nor does one Google does not vouch for — a verified address from no Google Workspace and of no
     * consumer domain, which a stale consumer Google account made with a company address would be.
     */
    @Test
    fun `a session's Google sign-in Google does not vouch for authenticates nothing`() {
        lenient().`when`(userRepository.findByEmail(email)).thenReturn(User(email = email, enabled = true))
        sessionHolds(googleSignIn(email, hostedDomain = null))

        filter(null)

        assertNull(authenticated())
    }

    /** The emergency brake: a session's sign-in stands only while ALLOWED_EMAIL_DOMAINS still lets its address in. */
    @Test
    fun `a session's Google sign-in of an address the allowed domains no longer admit authenticates nothing`() {
        val partner = "anna@partner.io"
        lenient().`when`(userRepository.findByEmail(partner)).thenReturn(User(email = partner, enabled = true))
        sessionHolds(googleSignIn(partner, hostedDomain = "partner.io"))

        filter(null)

        assertNull(authenticated())
    }

    /**
     * A CLI code is a token pair: it is asked for with the bearer access token the CLI page's sign-in has just made, and
     * never by the browser's session, which a refused or a long-forgotten sign-in may have left.
     */
    @Test
    fun `a request for a CLI code is authenticated by its access token alone, never by the session`() {
        user(enabled = true)
        sessionHolds(googleSignIn(email))

        filter(null, path = "/api/auth/cli-code")
        assertNull(authenticated(), "the session alone")

        filter(tokens.generateAccessToken(email), path = "/api/auth/cli-code")
        assertEquals(email, authenticated()?.name)
    }

    /**
     * A session stands only while the credentials version its sign-in was made at is its account's —
     * a reset, the take-over or a disable since ends it, as it ends the portal's tokens. One that recorded none stands for
     * nobody.
     */
    @Test
    fun `a session signed in before the account's credentials changed, or at no recorded version, authenticates nothing`() {
        `when`(userRepository.findByEmail(email)).thenReturn(User(email = email, credentialsVersion = 1))

        for (recorded in listOf(0, null)) {
            sessionHolds(googleSignIn(email), credentialsVersion = recorded)
            filter(null)
            assertNull(authenticated(), "recorded: $recorded")

            sessionHolds(portalUserAuthentication(), credentialsVersion = recorded)
            filter(null)
            assertNull(authenticated(), "a portal user's sign-in, recorded: $recorded")
        }

        sessionHolds(googleSignIn(email), credentialsVersion = 1)
        filter(null)
        assertEquals(email, authenticated()?.name, "recorded at the account's version")
    }

    /** Google's sign-in names the user by its subject and carries none of the portal's roles: the request runs as the portal's user. */
    @Test
    fun `a Google sign-in of an enabled user authenticates a request without a token as the portal's user, with their roles`() {
        user(enabled = true)
        sessionHolds(googleSignIn(email))

        filter(null)

        assertEquals(email, authenticated()?.name)
        assertEquals(listOf("ROLE_DEVELOPER"), authenticated()?.authorities?.map { it.authority })
    }

    /**
     * Setting the user onto the context loaded from the session wrote them into the session: from then on the browser's
     * cookie alone was that authentication. The request gets a context of its own, and the session's keeps its sign-in.
     */
    @Test
    fun `an access token authenticates the request in a context of its own, and the session keeps its sign-in`() {
        user(enabled = true)
        val signIn = googleSignIn(email)
        val session = sessionHolds(signIn)

        filter(tokens.generateAccessToken(email))

        assertEquals(email, authenticated()?.name)
        assertNotSame(session, SecurityContextHolder.getContext())
        assertSame(signIn, session.authentication)
    }

    /** An error page the request is forwarded to looks for the caller in the session, then here: one without a session has only this. */
    @Test
    fun `the request's user is kept with the request, for an error page it may be forwarded to`() {
        user(enabled = true)

        val chain = filter(tokens.generateAccessToken(email))

        val kept = RequestAttributeSecurityContextRepository().loadDeferredContext(chain.request as HttpServletRequest).get()
        assertEquals(email, kept.authentication?.name)
    }

    @Test
    fun `nor does a request without a token write the user it runs as into the session`() {
        user(enabled = true)
        val signIn = googleSignIn(email)
        val session = sessionHolds(signIn)

        filter(null)

        assertNotSame(session, SecurityContextHolder.getContext())
        assertSame(signIn, session.authentication)
    }

    /**
     * Only a sign-in authenticates a session: Google's, or a portal user's. Anything else got there some other way — an
     * agent's authentication, which a request carrying the agent's token and the browser's cookie used to write there.
     */
    @Test
    fun `a session holding anything but a sign-in authenticates nothing`() {
        sessionHolds(UsernamePasswordAuthenticationToken.authenticated("implement-bot", null, listOf(SimpleGrantedAuthority("ROLE_AGENT"))))

        val chain = filter(null)

        assertNull(authenticated())
        assertNotNull(chain.request)
    }

    /**
     * Reading the user failing for a reason of its own, the database answering: whether they are still enabled is unknown,
     * so they are not let in.
     */
    private fun userCannotBeRead() {
        doThrow(IllegalStateException("the user's row could not be read")).`when`(userRepository).findByEmail(email)
    }

    @Test
    fun `an access token whose user cannot be read authenticates nothing, whatever the session holds`() {
        user(enabled = true)
        sessionHolds(portalUserAuthentication())
        userCannotBeRead()

        val chain = filter(tokens.generateAccessToken(email))

        assertNull(authenticated())
        assertNotNull(chain.request, "the request goes on, unauthenticated, for the entry point to refuse")
    }

    @Test
    fun `a session whose user cannot be read authenticates nothing`() {
        user(enabled = true)
        sessionHolds(portalUserAuthentication())
        userCannotBeRead()

        val chain = filter(null)

        assertNull(authenticated())
        assertNotNull(chain.request)
    }

    /** The database out of reach while the user is read. */
    private fun databaseIsDown() {
        doThrow(CannotGetJdbcConnectionException("Failed to obtain JDBC Connection")).`when`(userRepository).findByEmail(email)
    }

    /**
     * A database that cannot be reached says nothing about who the caller is. Answered 401, the outage never shows as a 5xx,
     * every failed call costs a token refresh, and the CLI may drop its stored login: the API answers 503 in its error
     * shape instead, and the request goes no further — nor does the session's sign-in stand meanwhile, unchecked.
     */
    @Test
    fun `an API request whose user cannot be read because the database is down is answered 503, and goes no further`() {
        user(enabled = true)
        val signIn = portalUserAuthentication()
        databaseIsDown()

        for (token in listOf(tokens.generateAccessToken(email), null)) {
            sessionHolds(signIn)
            val endpoint = Endpoint()

            filter(token, chain = endpoint.chain)

            assertEquals(503, response.status)
            assertEquals(SERVICE_UNAVAILABLE_BODY, response.contentAsString)
            assertFalse(endpoint.reached, "the request goes no further")
            assertNull(authenticated())
        }
    }

    /** Deciding the person's project reads the database too: a connection or a transaction that cannot be had is the same outage. */
    @Test
    fun `an API request whose project cannot be decided because the database is down is answered 503 as well`() {
        user(enabled = true)
        val failures =
            listOf(
                CannotGetJdbcConnectionException("Failed to obtain JDBC Connection"),
                CannotCreateTransactionException("Could not open JPA EntityManager for transaction"),
                QueryTimeoutException("canceling statement due to statement timeout"),
            )

        for (failure in failures) {
            doThrow(failure).`when`(tenantAccessService).decide(anyString(), nullable(String::class.java))
            val endpoint = Endpoint()

            filter(tokens.generateAccessToken(email), project = "web", chain = endpoint.chain)

            assertEquals(503, response.status, failure.javaClass.simpleName)
            assertEquals(SERVICE_UNAVAILABLE_BODY, response.contentAsString, failure.javaClass.simpleName)
            assertFalse(endpoint.reached, failure.javaClass.simpleName)
        }
    }

    /**
     * A data error is no outage: a value the database rejects — a NUL in a text, say — tells about the request or the code,
     * not the database's health. The user stays unchecked, so the request goes on unauthenticated, as before, for the entry
     * point to answer 401.
     */
    @Test
    fun `an API request whose user lookup meets a data error goes on unauthenticated, not answered 503`() {
        user(enabled = true)
        val signIn = portalUserAuthentication()
        doThrow(DataIntegrityViolationException("invalid byte sequence for encoding \"UTF8\": 0x00"))
            .`when`(userRepository)
            .findByEmail(email)

        for (token in listOf(tokens.generateAccessToken(email), null)) {
            sessionHolds(signIn)
            val endpoint = Endpoint()

            filter(token, chain = endpoint.chain)

            assertTrue(endpoint.reached, "the request goes on, unauthenticated, for the entry point to refuse")
            assertEquals(200, response.status, "the filter answers nothing itself")
            assertNull(authenticated())
            assertNull(endpoint.tenant)
        }
    }

    /** Only the API answers in its JSON shape: anything else the browser opens while the database is down goes on as before. */
    @Test
    fun `outside the API, a user who cannot be read because the database is down goes on unauthenticated, as before`() {
        user(enabled = true)
        val signIn = portalUserAuthentication()
        databaseIsDown()
        sessionHolds(signIn)
        val endpoint = Endpoint()

        filter(null, path = "/actuator/health", chain = endpoint.chain)

        assertTrue(endpoint.reached)
        assertEquals(200, response.status)
        assertNull(authenticated())
    }

    /**
     * `user_roles` takes any role, MANAGER and the project roles included: a person in no organization holds none of them,
     * and runs as nobody — no tenant, and not the seed project.
     */
    @Test
    fun `a person in no organization runs as nobody, with the account's platform roles only`() {
        user(enabled = true, roles = setOf(Roles.USER, Roles.ADMIN, Roles.LEAD, Roles.MANAGER))
        answers(AccessDecision.Granted(TenantGrant.NOBODY))
        val endpoint = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/users/me/profile", chain = endpoint.chain)

        assertTrue(endpoint.reached)
        assertNull(endpoint.tenant)
        assertTrue(endpoint.nobody)
        assertFalse(TenantContext.isNobody(), "the thread forgets it when the request ends")
        assertEquals(setOf("ROLE_USER", "ROLE_ADMIN"), authenticated()?.authorities?.mapNotNull { it.authority }?.toSet())
    }

    /**
     * The nobody gate: a person in no organization is refused every API request but what is theirs
     * without one — before the chain, so no endpoint runs and nothing is audited. Endpoints with no role check of their own
     * (the sync, Jira's and GitHub's lists, a standalone Chat) are refused like the rest; so is a lookalike of an
     * allowed path, and the server's version by any method but GET.
     */
    @Test
    fun `a person in no organization is refused every API request but their own account's, and goes no further`() {
        user(enabled = true)
        answers(AccessDecision.Granted(TenantGrant.NOBODY))
        val refused =
            listOf(
                "GET" to "/api/delivery/page",
                "GET" to "/api/delivery/config",
                "POST" to "/api/delivery/sync-sources",
                "GET" to "/api/delivery/jira/projects",
                "GET" to "/api/delivery/github/members",
                "POST" to "/api/chat",
                "GET" to "/api/org",
                "GET" to "/api/settings/view",
                "GET" to "/api/users",
                "GET" to "/api/users/meeting",
                // Not one of the three controllers the allowlist names: nobody reaches only its own account's own
                // endpoints, not everything that happens to share their `/api/users/me/` prefix.
                "GET" to "/api/users/me/something-else",
                "POST" to "/api/system/info",
                "GET" to "/api/organizations",
                // Only the create itself: neither a path under it nor another method on it.
                "POST" to "/api/organizations/x",
                "PUT" to "/api/organizations",
                "POST" to "/api/organizations/",
                // Only accepting and declining an invitation, by POST: nothing else under /api/invitations/.
                "POST" to "/api/invitations/anything",
                "GET" to "/api/invitations/accept",
                "POST" to "/api/invitations/accept/x",
                "PUT" to "/api/invitations/decline",
                "GET" to "/api/org/invitations",
                "POST" to "/api/org/invitations",
            )

        for ((method, path) in refused) {
            val endpoint = Endpoint()

            filter(tokens.generateAccessToken(email), path = path, chain = endpoint.chain, method = method)

            assertEquals(403, response.status, "$method $path")
            assertTrue(response.contentAsString.contains("\"code\":\"NOT_A_MEMBER\""), "$method $path: ${response.contentAsString}")
            assertTrue(response.contentAsString.contains("You are not a member of any organization"), "$method $path")
            assertFalse(endpoint.reached, "$method $path")
            assertNull(authenticated(), "$method $path")
        }
    }

    /**
     * What a person in no organization still reaches, as nobody: signing in and asking who they are, their own account (any
     * spelling the security rules match), the server's version the CLI's `whoami` prints, the agent API (decided by its own
     * filter), making an organization, accepting or declining an invitation, and anything outside the API — Google's sign-in
     * hops among it.
     */
    @Test
    fun `a person in no organization reaches their own account, the server's version and what lies outside the API, as nobody`() {
        user(enabled = true)
        answers(AccessDecision.Granted(TenantGrant.NOBODY))
        val reached =
            listOf(
                "GET" to "/api/auth/me",
                "GET" to "/api/users/me/profile",
                "PUT" to "/api/users/me/tokens/projects",
                "POST" to "/api/users/me/tokens/test/github",
                "PUT" to "/api/users/me/last-project",
                "GET" to "/api/%75sers/me/tokens",
                "GET" to "/api/system/info",
                "GET" to "/api/agent/analyst/available",
                "POST" to "/api/organizations",
                "POST" to "/api/invitations/accept",
                "POST" to "/api/invitations/decline",
                "GET" to "/oauth2/authorization/google",
            )

        for ((method, path) in reached) {
            val endpoint = Endpoint()

            filter(tokens.generateAccessToken(email), path = path, chain = endpoint.chain, method = method)

            assertTrue(endpoint.reached, "$method $path")
            assertNull(endpoint.tenant, "$method $path")
            assertTrue(endpoint.nobody, "$method $path")
        }
    }

    /** A member's requests never meet the gate: the seed organization's people reach every path as before. */
    @Test
    fun `a member's requests are not held to the nobody gate`() {
        user(enabled = true)

        for (path in listOf("/api/delivery/config", "/api/chat", "/api/org")) {
            val endpoint = Endpoint()

            filter(tokens.generateAccessToken(email), path = path, chain = endpoint.chain)

            assertTrue(endpoint.reached, path)
            assertEquals(TestTenancy.SEED, endpoint.tenant, path)
            assertFalse(endpoint.nobody, path)
        }
    }

    /** The platform's administration never depends on the administrator's organization: TenantAccessService is not even asked. */
    @Test
    fun `a request to the platform's administration runs as nobody with the account's platform roles, whatever the organization`() {
        user(enabled = true, roles = setOf(Roles.USER, Roles.ADMIN, Roles.DEVELOPER))
        answers(AccessDecision.Refused(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended")))
        val endpoint = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/admin/organizations", project = "web", chain = endpoint.chain)

        assertTrue(endpoint.reached)
        assertNull(endpoint.tenant)
        assertTrue(endpoint.nobody)
        assertEquals(setOf("ROLE_USER", "ROLE_ADMIN"), authenticated()?.authorities?.mapNotNull { it.authority }?.toSet())
        verifyNoInteractions(tenantAccessService)
    }

    /**
     * The administration is every path the security rule gives it, matched as that rule matches a path — a PathPattern, on
     * the decoded path: `/api/admin` itself and a spelling with an encoded letter run as nobody too. A path that only begins
     * with the same letters is no part of it.
     */
    @Test
    fun `every spelling of the administration's path the security rule matches runs as nobody, and a lookalike does not`() {
        user(enabled = true, roles = setOf(Roles.USER, Roles.ADMIN, Roles.DEVELOPER))
        answers(AccessDecision.Refused(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended")))

        for (path in listOf("/api/admin", "/api/%61dmin/organizations")) {
            val endpoint = Endpoint()

            filter(tokens.generateAccessToken(email), path = path, project = "web", chain = endpoint.chain)

            assertTrue(endpoint.reached, path)
            assertNull(endpoint.tenant, path)
            assertTrue(endpoint.nobody, path)
        }
        verifyNoInteractions(tenantAccessService)
        val lookalike = Endpoint()
        filter(tokens.generateAccessToken(email), path = "/api/administration", project = "web", chain = lookalike.chain)
        assertEquals(403, response.status)
        assertFalse(lookalike.reached)
    }

    @Test
    fun `a request naming a project its user cannot reach is refused with the reason, and goes no further`() {
        user(enabled = true)
        answers(AccessDecision.Refused(TenantRefusal(TenantRefusal.NO_PROJECT_ACCESS, "You have no access to this project")))
        val endpoint = Endpoint()

        filter(tokens.generateAccessToken(email), project = "web", chain = endpoint.chain)

        assertEquals(403, response.status)
        assertEquals("""{"message":"You have no access to this project","code":"NO_PROJECT_ACCESS","errors":null}""", response.contentAsString)
        assertFalse(endpoint.reached, "the request goes no further")
        assertNull(authenticated())
    }

    @Test
    fun `the rest of the request runs in the project granted, and the thread forgets it however the request ends`() {
        user(enabled = true)
        val project = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        answers(AccessDecision.Granted(TenantGrant(project, setOf(Roles.DEVELOPER), member = true)))
        var seen: Tenant? = null
        val failing =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    seen = TenantContext.get()
                    error("the controller failed")
                }
            }

        assertThrows(IllegalStateException::class.java) { filter(tokens.generateAccessToken(email), chain = MockFilterChain(failing)) }

        assertEquals(project, seen)
        assertNull(TenantContext.get())
    }

    /** Naming no project, a request runs where [TenantAccessService] falls back to for its person: their last project. */
    @Test
    fun `a request naming no project runs in the project TenantAccessService falls back to`() {
        user(enabled = true)
        val last = Tenant(UUID.randomUUID(), UUID.randomUUID(), "last")
        `when`(tenantAccessService.decide(email, null)).thenReturn(AccessDecision.Granted(TenantGrant(last, setOf(Roles.QA), member = true)))
        val endpoint = Endpoint()

        filter(tokens.generateAccessToken(email), chain = endpoint.chain)

        assertTrue(endpoint.reached)
        assertEquals(last, endpoint.tenant)
        assertEquals(setOf("ROLE_QA"), authenticated()?.authorities?.mapNotNull { it.authority }?.toSet())
    }

    /** A pooled thread runs one request after another: a tenant one of them left there must not reach the next. */
    @Test
    fun `a request nobody authenticates runs in no project, whatever tenant the thread was left with`() {
        val endpoint = Endpoint()

        TenantContext.run(Tenant(UUID.randomUUID(), UUID.randomUUID(), "left-over")) { filter(null, chain = endpoint.chain) }

        assertTrue(endpoint.reached)
        assertNull(endpoint.tenant)
    }

    /**
     * Signing in needs nobody, and nor does making an account or following one of its mailed links. A browser may still
     * send the token or the session of whoever used it last — someone whose organization is suspended, say — and that must
     * neither be checked nor refused there: the request runs unauthenticated with no tenant set, as any anonymous one does
     * — not as nobody ([TenantContext.runAsNobody]).
     */
    @Test
    fun `the sign-in endpoints run unauthenticated with no tenant set, whatever token or session the request carries`() {
        answers(AccessDecision.Refused(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended")))
        val token = tokens.generateAccessToken(email)
        val signIn =
            listOf(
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
        assertEquals(signIn.toSet(), JwtAuthenticationFilter.SIGN_IN_PATHS, "every endpoint SecurityConfiguration lets anybody call to sign in")

        for (path in signIn) {
            sessionHolds(googleSignIn(email))
            val endpoint = Endpoint()

            TenantContext.run(Tenant(UUID.randomUUID(), UUID.randomUUID(), "left-over")) {
                filter(token, path = path, project = "web", chain = endpoint.chain)
            }

            assertEquals(200, response.status, path)
            assertTrue(endpoint.reached, path)
            assertNull(endpoint.tenant, path)
            assertFalse(endpoint.nobody, path)
            assertNull(authenticated(), path)
        }
        verifyNoInteractions(userRepository, tenantAccessService)
    }

    /**
     * The UI asks who it is on every start, naming the project it last had open; that project may be out of the person's
     * reach by now, and the answer must still come — about the project the request did run in.
     */
    @Test
    fun `asking who one is runs in the person's own project when the one named is out of reach, and only there`() {
        user(enabled = true)
        val own = Tenant(UUID.randomUUID(), UUID.randomUUID(), "own")
        `when`(tenantAccessService.decide(email, "stale"))
            .thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.NO_PROJECT_ACCESS, "You have no access to this project")))
        `when`(tenantAccessService.decide(email, null)).thenReturn(AccessDecision.Granted(TenantGrant(own, setOf(Roles.DEVELOPER), member = true)))
        val me = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/auth/me", project = "stale", chain = me.chain)

        assertTrue(me.reached)
        assertEquals(own, me.tenant)
        val elsewhere = Endpoint()
        filter(tokens.generateAccessToken(email), project = "stale", chain = elsewhere.chain)
        assertEquals(403, response.status)
        assertFalse(elsewhere.reached)
    }

    /** A member of an organization that is not active is answered who they are — as nobody, so the answer can say why. */
    @Test
    fun `asking who one is runs as nobody when the organization is not active, and every other request stays refused`() {
        user(enabled = true)
        `when`(
            tenantAccessService.decide(email, "web"),
        ).thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended")))
        val me = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/auth/me", project = "web", chain = me.chain)

        assertTrue(me.reached)
        assertNull(me.tenant)
        assertTrue(me.nobody)
        verify(tenantAccessService, never()).decide(email, null)
        val elsewhere = Endpoint()
        filter(tokens.generateAccessToken(email), project = "web", chain = elsewhere.chain)
        assertEquals(403, response.status)
        assertTrue(response.contentAsString.contains("ORG_NOT_ACTIVE"))
        assertFalse(elsewhere.reached)
    }

    /** Asking who one is, too, is every spelling the security rules read as such: one with an encoded letter included. */
    @Test
    fun `asking who one is in an encoded spelling runs as nobody when the organization is not active`() {
        user(enabled = true)
        `when`(
            tenantAccessService.decide(email, "web"),
        ).thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.ORG_NOT_ACTIVE, "Acme is suspended")))
        val me = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/%61uth/me", project = "web", chain = me.chain)

        assertTrue(me.reached)
        assertNull(me.tenant)
        assertTrue(me.nobody)
    }

    /** A person in no organization whose page still names a project is answered who they are, as nobody. */
    @Test
    fun `asking who one is runs as nobody for a person in no organization, whatever project a stale page names`() {
        user(enabled = true)
        `when`(tenantAccessService.decide(email, "web"))
            .thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.NOT_A_MEMBER, "You are not a member of any organization")))
        `when`(tenantAccessService.decide(email, null)).thenReturn(AccessDecision.Granted(TenantGrant.NOBODY))
        val me = Endpoint()

        filter(tokens.generateAccessToken(email), path = "/api/auth/me", project = "web", chain = me.chain)

        assertTrue(me.reached)
        assertNull(me.tenant)
        assertTrue(me.nobody)
    }

    @Test
    fun `the project a download link names is read from its query string as sent, under a name no endpoint uses for its own`() {
        val name = JwtAuthenticationFilter.PROJECT_PARAMETER

        assertEquals("cruiseProject", name)
        assertEquals("web", JwtAuthenticationFilter.queryParameter("tab=log&cruiseProject=web&page=2", name))
        assertEquals("acme api", JwtAuthenticationFilter.queryParameter("cruiseProject=acme%20api", name))
        assertNull(JwtAuthenticationFilter.queryParameter("project=SD", name), "the Jira statuses endpoint's own parameter")
        assertNull(JwtAuthenticationFilter.queryParameter("cruiseProjects=web&cruiseProject", name))
        assertNull(JwtAuthenticationFilter.queryParameter(null, name))
        assertEquals("%zz", JwtAuthenticationFilter.queryParameter("cruiseProject=%zz", name), "no percent-encoding: kept, and refused as no project")
    }

    /**
     * A controller reads the request's rights from its `@AuthenticationPrincipal` as often as from the authentication: the
     * two must agree, whichever way the request was authenticated, and the principal stays the same enabled account.
     */
    @Test
    fun `the request's principal holds the request's roles, whether a token or the session authenticated it`() {
        user(enabled = true, roles = setOf(Roles.USER, Roles.DEVELOPER))
        answers(AccessDecision.Granted(TenantGrant(Tenant(UUID.randomUUID(), UUID.randomUUID()), setOf(Roles.MANAGER, Roles.QA), member = true)))
        val expected = setOf("ROLE_USER", "ROLE_MANAGER", "ROLE_QA")

        filter(tokens.generateAccessToken(email))
        assertPrincipalHolds(expected)

        sessionHolds(googleSignIn(email))
        filter(null)
        assertPrincipalHolds(expected)
    }

    private fun assertPrincipalHolds(roles: Set<String>) {
        val authentication = requireNotNull(authenticated()) { "the request is authenticated" }
        val principal = authentication.principal as UserDetails
        assertEquals(roles, authentication.authorities.mapNotNull { it.authority }.toSet())
        assertEquals(roles, principal.authorities.mapNotNull { it.authority }.toSet())
        assertEquals(email, principal.username)
        assertTrue(principal.isEnabled)
        assertEquals("", principal.password, "no password hash rides along with the request")
    }

    private companion object {
        const val SERVICE_UNAVAILABLE_BODY = """{"message":"The service is temporarily unavailable","code":"SERVICE_UNAVAILABLE","errors":null}"""
    }
}
