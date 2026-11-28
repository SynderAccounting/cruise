package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles

/**
 * A browser that signed in with Google holds an HTTP session, and the session holds a security context: Google sign-in
 * stores one there. A link the browser opens by itself carries no token and is authenticated by the session alone. So disabling
 * a user has to reach the session too, or their browser keeps every right its sign-in gave it.
 *
 * And the session holds that sign-in and nothing else: whoever a request's access token authenticates is the request's
 * alone, never written into the session it came with — or the browser's cookie would be that authentication from then on.
 *
 * Only the real filter chain can say what a session authenticates; it runs here in-process, because a session holding a
 * context is something only a Google round trip produces over HTTP. The probe is the person's own profile, an API path
 * every signed-in person reaches — a person in no organization too (NobodyGateIntegrationTest).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class SessionAuthenticationIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var userRepository: UserRepository

    @Autowired lateinit var roleRepository: RoleRepository

    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val email = "session-authentication-test@acme.example"

    /** Who the last request reached the endpoint as. */
    private var seen: Authentication? = null

    @AfterEach
    fun cleanUp() {
        userRepository.findByEmail(email)?.let(userRepository::delete)
    }

    private data class Outcome(
        val status: Int,
        val authenticatedAs: String?,
    )

    private fun portalUser(role: String = Roles.USER): User =
        userRepository.save(
            User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roleRepository.findByName(role)))),
        )

    /**
     * A request of [path] — a GET unless [method] says otherwise — with the browser's [session] when it has one and, if
     * given, an access [token].
     */
    private fun request(
        path: String,
        session: MockHttpSession?,
        token: String? = null,
        method: String = "GET",
    ): MockHttpServletRequest =
        MockHttpServletRequest(method, path).apply {
            session?.let(::setSession)
            token?.let { addHeader("Authorization", "Bearer $it") }
        }

    /** [request] through the security filter chain, to an endpoint that records who it was reached as. */
    private fun run(request: MockHttpServletRequest): Outcome {
        val response = MockHttpServletResponse()
        seen = null
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    seen = SecurityContextHolder.getContext().authentication
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return Outcome(response.status, seen?.name)
    }

    private fun get(
        path: String,
        session: MockHttpSession?,
        token: String? = null,
    ): Outcome = run(request(path, session, token))

    @Test
    fun `a browser session stops authenticating the moment its user is disabled`() {
        val user = portalUser()
        val token = jwtTokenProvider.accessTokenOf(email, userRepository)
        val browser = sessionAfterGoogleSignIn(email, credentialsVersion = userRepository.credentialsVersionOf(email))
        assertThat(get("/api/users/me/profile", browser, token)).isEqualTo(Outcome(200, email))
        assertThat(get("/api/users/me/profile", browser)).describedAs("a link the browser opens: the session alone").isEqualTo(Outcome(200, email))

        user.enabled = false
        userRepository.save(user)

        assertThat(get("/api/users/me/profile", browser, token).status).isEqualTo(401)
        assertThat(get("/api/users/me/profile", browser).status).describedAs("a link the browser opens: the session alone").isEqualTo(401)
    }

    /**
     * The portal refuses a Google sign-in that has no account to sign into and makes none (sign-up closed, say). Its session
     * — Google vouches for the address, the domains let it in, and it even records a credentials version — still reaches no
     * account: the lookup finds none.
     */
    @Test
    fun `the session of a Google sign-in the portal refused authenticates nothing`() {
        val nobody = "session-nobody-${UUID.randomUUID().toString().take(8)}@acme.example"
        assertThat(userRepository.findAllByEmailInAnyCase(nobody)).isEmpty()

        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn(nobody, credentialsVersion = 0)).status).isEqualTo(401)

        // The same sign-in once the address has an account is authenticated: only the lookup found nobody above.
        userRepository.save(User(email = nobody, authProvider = AuthProvider.GOOGLE))
        try {
            val signedIn = sessionAfterGoogleSignIn(nobody, credentialsVersion = userRepository.credentialsVersionOf(nobody))
            assertThat(get("/api/users/me/profile", signedIn)).isEqualTo(Outcome(200, nobody))
        } finally {
            userRepository.findByEmail(nobody)?.let(userRepository::delete)
        }
    }

    /**
     * Spring keeps Google's sign-in in the session before the portal's handler can refuse it. Of an
     * address Google has not verified it is nobody's — though that address's account exists and is enabled — or a refused
     * sign-in would be its account's every way the session reaches.
     */
    @Test
    fun `the session of a Google sign-in Google has not verified authenticates nothing, though its account is enabled`() {
        portalUser()

        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn(email, verified = false)).status).isEqualTo(401)
        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn(email, verified = null)).status).isEqualTo(401)
        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn(email, credentialsVersion = userRepository.credentialsVersionOf(email))))
            .describedAs("verified")
            .isEqualTo(Outcome(200, email))
    }

    /**
     * Nor does a sign-in Google is not authoritative for — a verified address from no Workspace and
     * of no consumer domain, which a stale consumer Google account made with a company address would be.
     */
    @Test
    fun `the session of a Google sign-in Google does not vouch for authenticates nothing, though its account is enabled`() {
        portalUser()

        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn(email, hostedDomain = null)).status).isEqualTo(401)
    }

    /**
     * A one-time code for the Cruise CLI is a token pair: it is made from a bearer access token only — the one the CLI page's
     * own sign-in just made — never from the browser's session, which a refused or long-forgotten sign-in may have left.
     */
    @Test
    fun `a CLI code is never asked for by the session, only by an access token`() {
        portalUser()
        val browser = sessionAfterGoogleSignIn(email, credentialsVersion = userRepository.credentialsVersionOf(email))

        assertThat(run(request("/api/auth/cli-code", browser, method = "POST")).status).isEqualTo(401)
        assertThat(seen).describedAs("the endpoint is not reached").isNull()
        assertThat(run(request("/api/auth/cli-code", browser, jwtTokenProvider.accessTokenOf(email, userRepository), method = "POST")))
            .isEqualTo(Outcome(200, email))
    }

    /**
     * When the user cannot be read, nobody can say whether they may still come in, so they may not. PostgreSQL cannot
     * even compare a text holding a NUL character, so an email with one makes the lookup itself fail: a data error
     * (SQLSTATE class 22, a DataIntegrityViolationException to Spring), not an outage, so the request goes on
     * unauthenticated and the API answers 401.
     */
    @Test
    fun `a session whose user cannot be read authenticates nothing`() {
        assertThat(get("/api/users/me/profile", sessionAfterGoogleSignIn("kate\u0000@acme.example")).status).isEqualTo(401)
    }

    /**
     * Google's sign-in names the user by its subject and carries none of the portal's roles: the session runs as the portal's
     * user, with the roles they hold now — LEAD in the seed project, as a member of the seed organization.
     */
    @Test
    fun `a request without a token runs as the portal's user of the Google sign-in, with the roles they have now`() {
        TenancyMembers(members, projectMembers, roleRepository)
            .join(portalUser(role = Roles.LEAD), SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to setOf(Roles.LEAD)))

        val browser = sessionAfterGoogleSignIn(email, credentialsVersion = userRepository.credentialsVersionOf(email))
        assertThat(get("/api/users/me/profile", browser)).isEqualTo(Outcome(200, email))
        assertThat(seen?.authorities?.map { it.authority }).containsExactly("ROLE_LEAD")
    }

    @Test
    fun `a request its access token authenticates leaves the browser's session holding the Google sign-in`() {
        portalUser()
        val browser = sessionAfterGoogleSignIn(email)
        val signIn = contextIn(browser)?.authentication

        assertThat(get("/api/users/me/profile", browser, jwtTokenProvider.accessTokenOf(email, userRepository))).isEqualTo(Outcome(200, email))

        assertThat(contextIn(browser)?.authentication).isSameAs(signIn)
    }

    @Test
    fun `nor does a request its access token authenticates start a session`() {
        portalUser()
        val request = request("/api/users/me/profile", session = null, token = jwtTokenProvider.accessTokenOf(email, userRepository))

        assertThat(run(request)).isEqualTo(Outcome(200, email))

        assertThat(request.getSession(false)).isNull()
    }

    /**
     * Only a sign-in authenticates a session. An agent's authentication got into a browser's session from a request that
     * carried the agent's token and the browser's cookie: from then on the cookie alone was the agent.
     */
    @Test
    fun `a session holding anything but a sign-in authenticates nothing`() {
        val agent = UsernamePasswordAuthenticationToken.authenticated("implement-bot", null, listOf(SimpleGrantedAuthority("ROLE_${Roles.AGENT}")))
        val browser = sessionHolding(agent)

        assertThat(get("/api/users/me/profile", browser).status).isEqualTo(401)
        assertThat(get("/api/agent/implement/available", browser).status).isEqualTo(401)
    }
}
