package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AuthService
import com.synder.cruise.security.service.EmailTokens
import com.synder.cruise.security.service.MemberAccessLost
import com.synder.cruise.security.service.PasswordResetService
import com.synder.cruise.security.service.UserIdentitiesService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.web.FilterChainProxy
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A Google sign-in through the portal's own handler, with the sign-up mode CLOSED as
 * shipped: an address Google has not verified, or one Google is not authoritative for (no
 * Workspace, no consumer domain), reaches nothing; a new address becomes an account only as the mode allows; an account
 * whose address was never confirmed is taken over by its owner (the pre-hijack rule); and a member stays one whatever
 * Google says.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
@RecordApplicationEvents
class GoogleSignInIntegrationTest {
    @Autowired lateinit var google: OAuth2AuthenticationSuccessHandler

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var accessTokens: AccessTokenAuthenticator

    @Autowired lateinit var authService: AuthService

    @Autowired lateinit var passwordResetService: PasswordResetService

    @Autowired lateinit var userIdentitiesService: UserIdentitiesService

    @Autowired lateinit var emailTokens: EmailTokens

    /** What the application published during the test: a change of someone's access or credentials, among the rest. */
    @Autowired lateinit var events: ApplicationEvents

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var clientRegistrations: ClientRegistrationRepository

    /** Spring Boot's in-memory store of authorized clients: what the security chain kept them in by default. */
    @Autowired lateinit var inMemoryClients: OAuth2AuthorizedClientService

    @Value("\${app.frontend-url:http://localhost:5173}")
    lateinit var frontendUrl: String

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val tag = UUID.randomUUID().toString().take(8)
    private val newcomer = "google-new-$tag@acme.example"
    private val taken = "google-taken-$tag@acme.example"
    private val member = "google-member-$tag@acme.example"

    @AfterEach
    fun tearDown() {
        setMode("CLOSED")
        listOf(newcomer, taken, member).forEach { address -> users.findAllByEmailInAnyCase(address).forEach(users::delete) }
    }

    private fun account(
        email: String,
        password: String?,
        verified: Boolean,
    ): User {
        val user =
            User(
                email = email,
                password = password?.let(passwords::encode),
                authProvider = AuthProvider.LOCAL,
                emailVerifiedAt = if (verified) Instant.now() else null,
            )
        user.roles.add(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(user)
    }

    /**
     * Google signs [address] in — saying whether it has [verified] it, from the Google Workspace of [hostedDomain] (none for
     * a consumer account) — through the portal's handler, in the browser's [request]; answers where the browser is sent.
     */
    private fun googleSignIn(
        address: String,
        verified: Boolean = true,
        hostedDomain: String? = "acme.example",
        request: MockHttpServletRequest = MockHttpServletRequest(),
        subject: String = "google-$address",
    ): String {
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject(subject)
                .claim("email", address)
                .claim("email_verified", verified)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .claims { claims -> hostedDomain?.let { claims["hd"] = it } }
                .build()
        return handled(idToken, request)
    }

    /**
     * Google's sign-in of [idToken] through the portal's handler, as Spring hands it over: Spring has already kept the sign-in's
     * authorized client — Google's tokens of it — through the security chain's repository, and the sign-in as the request's
     * security context, saved into the browser's session ([request]'s) — what the handler must undo when it refuses. Answers
     * where the browser is sent.
     */
    private fun handled(
        idToken: OidcIdToken,
        request: MockHttpServletRequest,
    ): String {
        val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
        val signIn = OAuth2AuthenticationToken(DefaultOidcUser(authorities, idToken), authorities, GOOGLE)
        lastSignIn = signIn
        val response = MockHttpServletResponse()
        chainsAuthorizedClients().saveAuthorizedClient(authorizedClientOf(signIn), signIn, request, response)
        val context = SecurityContextImpl(signIn)
        SecurityContextHolder.setContext(context)
        HttpSessionSecurityContextRepository().saveContext(context, request, response)
        try {
            google.onAuthenticationSuccess(request, response, signIn)
            answered = response
            return requireNotNull(response.redirectedUrl)
        } finally {
            remaining = SecurityContextHolder.getContext().authentication
            SecurityContextHolder.clearContext()
        }
    }

    /** What the request's security context held once the handler was done with it. */
    private var remaining: Authentication? = null

    /** What the handler answered the last sign-in with: the redirect, and the cookie its one-time code is exchanged with. */
    private var answered = MockHttpServletResponse()

    /** The last sign-in [handled] handed to the handler. */
    private var lastSignIn: OAuth2AuthenticationToken? = null

    /** Where the security chain's Google sign-in keeps a sign-in's authorized client: its login filter's repository. */
    private fun chainsAuthorizedClients(): OAuth2AuthorizedClientRepository {
        val login =
            securityFilterChain.filterChains
                .flatMap { it.filters }
                .filterIsInstance<OAuth2LoginAuthenticationFilter>()
                .single()
        return ReflectionTestUtils.getField(login, "authorizedClientRepository") as OAuth2AuthorizedClientRepository
    }

    /** The authorized client Spring makes of [signIn]: Google's tokens of it, kept under the sign-in's name. */
    private fun authorizedClientOf(signIn: OAuth2AuthenticationToken): OAuth2AuthorizedClient =
        OAuth2AuthorizedClient(
            requireNotNull(clientRegistrations.findByRegistrationId(GOOGLE)),
            signIn.name,
            OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "google-access-token", Instant.now(), Instant.now().plusSeconds(3600)),
        )

    /** The authorized client of [lastSignIn] the security chain still has for the browser of [request]; null when none. */
    private fun authorizedClientLeft(request: MockHttpServletRequest): OAuth2AuthorizedClient? =
        chainsAuthorizedClients().loadAuthorizedClient(GOOGLE, requireNotNull(lastSignIn), request)

    /** The authorized client of [lastSignIn] in Spring Boot's in-memory store; null when none. */
    private fun authorizedClientInMemory(): OAuth2AuthorizedClient? = inMemoryClients.loadAuthorizedClient(GOOGLE, requireNotNull(lastSignIn).name)

    private fun signedIn(redirect: String) = assertThat(redirect).startsWith("$frontendUrl/oauth2/callback?code=")

    /** The hard prerequisite of letting every domain in — an unverified claim neither signs in nor takes over. */
    @Test
    fun `an address Google has not verified is refused before anything, and reaches no account`() {
        account(taken, password = "a password of the account's", verified = false)

        assertThat(googleSignIn(taken, verified = false)).isEqualTo("$frontendUrl/login?error=unverified")
        assertThat(googleSignIn(newcomer, verified = false)).isEqualTo("$frontendUrl/login?error=unverified")

        val untouched = users.findByEmail(taken)!!
        assertThat(passwords.matches("a password of the account's", untouched.password)).isTrue()
        assertThat(untouched.emailVerifiedAt).isNull()
        assertThat(untouched.credentialsChangedAt).isNull()
        assertThat(users.findAllByEmailInAnyCase(newcomer)).isEmpty()
    }

    @Test
    fun `while sign-up is CLOSED, a new address becomes an account only from a Workspace of a company domain`() {
        assertThat(googleSignIn(newcomer, hostedDomain = null)).isEqualTo("$frontendUrl/login?error=google_not_authoritative")
        assertThat(googleSignIn(newcomer, hostedDomain = "elsewhere.example")).isEqualTo("$frontendUrl/login?error=signup_closed")
        assertThat(users.findAllByEmailInAnyCase(newcomer)).describedAs("no row is written").isEmpty()

        signedIn(googleSignIn(newcomer))

        val user = users.findByEmail(newcomer)!!
        assertThat(user.authProvider).isEqualTo(AuthProvider.GOOGLE)
        assertThat(user.emailVerifiedAt).isNotNull()
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("nobody is joined: people come in by invitation").isNull()
    }

    @Test
    fun `with sign-up open to invitations, a new address gets an account, and joins nothing from another Workspace`() {
        setMode("INVITE_ONLY")

        signedIn(googleSignIn(newcomer, hostedDomain = "elsewhere.example"))

        val user = users.findByEmail(newcomer)!!
        assertThat(user.emailVerifiedAt).isNotNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull()).isNull()
    }

    /**
     * The pre-hijack rule: whoever chose the address for the account loses it to the address's owner —
     * every token made from the account before, in the take-over's second too — and the owner's own
     * tokens, made at the take-over, stand.
     */
    @Test
    fun `a Google sign-in takes over an account whose address was never confirmed, and ends the tokens made before`() {
        account(taken, password = "a password someone else set", verified = false)
        val before = tokens.accessTokenOf(taken, users)
        val version = users.findByEmail(taken)!!.credentialsVersion
        assertThat(users.findByEmail(taken)!!.lastSeenAt).isNull()
        events.clear()

        val redirect = googleSignIn(taken)

        signedIn(redirect)
        val changed = users.findByEmail(taken)!!
        assertThat(changed.lastSeenAt).describedAs("last active: a Google sign-in issues tokens").isNotNull()
        assertThat(changed.password).isNull()
        assertThat(changed.credentialsVersion).isEqualTo(version + 1)
        assertThat(changed.credentialsChangedAt).isNotNull()
        assertThat(changed.emailVerifiedAt).isNotNull()
        assertThat(accessTokens.userOf("Bearer $before")).describedAs("a token of the password's").isNull()
        assertThat(events.stream(MemberAccessLost::class.java))
            .describedAs("the live connections of the password's close")
            .contains(MemberAccessLost(taken))
        val owners = requireNotNull(google.exchange(answered))
        assertThat(accessTokens.userOf("Bearer ${owners.accessToken}")?.username).describedAs("the owner's own").isEqualTo(taken)
    }

    /**
     * The code a sign-in ends with opens in the browser that signed in and in no other: it needs the cookie the sign-in
     * set there. So a link made from somebody's own fresh code signs no other browser into that account, and a link that
     * leaked is of no use — and either attempt spends the code.
     */
    @Test
    fun `a sign-in's code opens only with the cookie of the browser that signed in`() {
        signedIn(googleSignIn(newcomer))
        val code = requireNotNull(answered.redirectedUrl).substringAfter("code=")
        assertThat(answered.getHeaders(HttpHeaders.SET_COOKIE).single { it.startsWith("cruise_sign_in_code=") })
            .contains("HttpOnly", "SameSite=Lax", "Path=/api/auth/oauth2/exchange", "Max-Age=60")

        assertThat(google.exchangeCode(code, MockHttpServletRequest(), MockHttpServletResponse())).describedAs("another browser").isNull()
        assertThat(google.exchange(answered)).describedAs("spent by the attempt").isNull()

        // A second sign-in, and somebody else's cookie with its code: still nothing.
        signedIn(googleSignIn(newcomer))
        val other = answered
        signedIn(googleSignIn(newcomer))
        val swapped = browserOf(other)
        assertThat(google.exchangeCode(requireNotNull(answered.redirectedUrl).substringAfter("code="), swapped, MockHttpServletResponse())).isNull()

        signedIn(googleSignIn(newcomer))
        val exchanged = MockHttpServletResponse()
        val own = google.exchangeCode(requireNotNull(answered.redirectedUrl).substringAfter("code="), browserOf(answered), exchanged)
        assertThat(tokens.getEmailFromToken(requireNotNull(own).accessToken)).isEqualTo(newcomer)
        assertThat(
            exchanged.getHeaders(HttpHeaders.SET_COOKIE).single(),
        ).describedAs("the cookie is ended").startsWith("cruise_sign_in_code=;").contains("Max-Age=0")
    }

    /**
     * A token names an address, and an account made again at that address after a delete takes none of
     * the deleted one's tokens — every account starts at a random credentials version, so a token of the deleted account, or
     * one that carries no version, stands for no account made since.
     */
    @Test
    fun `an account made again after a delete takes none of the deleted one's tokens`() {
        signedIn(googleSignIn(newcomer))
        val first = requireNotNull(google.exchange(answered))
        assertThat(tokens.getEmailFromToken(authService.refresh(RefreshTokenRequest(first.refreshToken)).accessToken)).isEqualTo(newcomer)

        users.delete(users.findByEmail(newcomer)!!)
        signedIn(googleSignIn(newcomer))

        assertThatThrownBy { authService.refresh(RefreshTokenRequest(first.refreshToken)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(accessTokens.userOf("Bearer ${first.accessToken}")).describedAs("its access token").isNull()
    }

    /**
     * The take-over writes the password, the change and the confirmation alone. A disable and a rename that land
     * after the sign-in read the account — simulated by changing the row behind the account it has read — stand.
     */
    @Test
    fun `the take-over writes only its own columns, so an account disabled meanwhile stays disabled`() {
        val user = account(taken, password = "a password someone else set", verified = false)

        TransactionTemplate(transactionManager).executeWithoutResult {
            users.findById(user.id!!)
            jdbc.update("UPDATE users SET enabled = false, first_name = 'Renamed' WHERE id = ?", user.id)
            googleSignIn(taken)
        }

        val after = users.findById(user.id!!).get()
        assertThat(after.enabled).isFalse()
        assertThat(after.firstName).isEqualTo("Renamed")
        assertThat(after.password).isNull()
        assertThat(after.emailVerifiedAt).isNotNull()
    }

    /** Security review of 16 November: an address now held by another Google account opens nothing of the account it signed in. */
    @Test
    fun `an account signs in with the Google account of its first Google sign-in, not with the address alone`() {
        val user = account(taken, password = "my own password", verified = true)
        TenancyMembers(members, projectMembers, roles).join(user, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        signedIn(googleSignIn(taken))

        assertThat(googleSignIn(taken, subject = "somebody-else")).isEqualTo("$frontendUrl/login?error=google_account_changed")
        assertThat(userIdentitiesService.googleSubjectOf(user.id!!)).isEqualTo("google-$taken")

        signedIn(googleSignIn(taken))

        // Its Google account renamed to another address of an account of its own: the first account stays bound to it, so
        // whoever is given the old address next does not open it.
        val renamed = account(newcomer, password = null, verified = true)
        TenancyMembers(members, projectMembers, roles).join(renamed, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        signedIn(googleSignIn(newcomer, subject = "google-$taken"))
        assertThat(userIdentitiesService.googleSubjectOf(user.id!!)).isEqualTo("google-$taken")
        assertThat(googleSignIn(taken, subject = "the next holder of the address")).isEqualTo("$frontendUrl/login?error=google_account_changed")
    }

    /**
     * The pre-hijack rule leaves a confirmed address's account as it is: a member — as every account made before release
     * 6a-2 is — keeps its password.
     */
    @Test
    fun `an account whose address is confirmed keeps its password`() {
        val user = account(taken, password = "my own password", verified = true)
        TenancyMembers(members, projectMembers, roles).join(user, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        val version = users.findByEmail(taken)!!.credentialsVersion

        signedIn(googleSignIn(taken))

        val kept = users.findByEmail(taken)!!
        assertThat(passwords.matches("my own password", kept.password)).isTrue()
        assertThat(kept.credentialsVersion).isEqualTo(version)
        assertThat(kept.credentialsChangedAt).isNull()
    }

    /**
     * The fail-safe of the `hd` rule: the join never looks further for anyone who is a member already — signed in from
     * another Workspace, they stay one. Signed in from no Workspace, an address Google does not host is refused, and the member stays one all the same.
     */
    @Test
    fun `a member of the seed organization stays one, whatever Google says of the Workspace`() {
        val user = account(member, password = null, verified = true)
        TenancyMembers(members, projectMembers, roles).join(user, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))

        signedIn(googleSignIn(member, hostedDomain = "elsewhere.example"))
        assertThat(googleSignIn(member, hostedDomain = null)).isEqualTo("$frontendUrl/login?error=google_not_authoritative")

        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull()?.orgId).isEqualTo(SeedTenancy.ORG_ID)
    }

    /**
     * Of an address Google does not host, `email_verified` says only that it was verified once, when
     * the Google account was made — a former holder of the mailbox may own that Google account. So a verified address from
     * no Workspace and of no consumer domain signs into no account — confirmed or not, which it would otherwise take over —
     * and makes none, whatever the sign-up mode.
     */
    @Test
    fun `an address Google does not host, verified but from no Workspace, reaches no account and makes none`() {
        setMode("INVITE_ONLY")
        account(taken, password = "a password of the account's", verified = false)
        account(member, password = "my own password", verified = true)

        for (address in listOf(taken, member, newcomer)) {
            assertThat(googleSignIn(address, hostedDomain = null)).describedAs(address).isEqualTo("$frontendUrl/login?error=google_not_authoritative")
        }

        val untouched = users.findByEmail(taken)!!
        assertThat(passwords.matches("a password of the account's", untouched.password)).isTrue()
        assertThat(untouched.emailVerifiedAt).isNull()
        assertThat(untouched.credentialsChangedAt).isNull()
        assertThat(users.findAllByEmailInAnyCase(newcomer)).isEmpty()
    }

    /**
     * Google is authoritative for its consumer accounts' addresses (Gmail's): an address of a domain on the server's list
     * needs no Workspace. This context lets in acme.example alone (ALLOWED_EMAIL_DOMAINS), so acme.example stands in for gmail.com
     * on the list for the length of the test.
     */
    @Test
    fun `an address of a Google consumer domain needs no Workspace`() {
        account(member, password = null, verified = true)
        val seeded = platformValue(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS)
        try {
            setPlatform(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, """["acme.example"]""")

            signedIn(googleSignIn(member, hostedDomain = null))
        } finally {
            setPlatform(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, seeded)
        }
        assertThat(googleSignIn(member, hostedDomain = null)).isEqualTo("$frontendUrl/login?error=google_not_authoritative")
    }

    /** A browser's request that comes with its HTTP session, as the sign-in's callback does. */
    private fun browser(): MockHttpServletRequest = MockHttpServletRequest().apply { setSession(MockHttpSession()) }

    /**
     * The status of an API call the browser makes with [session]'s cookie and no token — a download link's — through the
     * security filter chain, to an endpoint that answers 200 to whoever reaches it.
     */
    private fun apiCallWith(session: MockHttpSession): Int {
        val request = MockHttpServletRequest("GET", "/api/delivery/page").apply { setSession(session) }
        val response = MockHttpServletResponse()
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return response.status
    }

    /**
     * [block] while the database refuses every write to the account of [email] — a trigger raises an error on its UPDATE,
     * as a write fails for real — and the trigger gone afterwards.
     */
    private fun <T> withWritesRefused(
        email: String,
        block: () -> T,
    ): T {
        jdbc.execute(
            "CREATE OR REPLACE FUNCTION google_sign_in_test_refuse_write() RETURNS trigger LANGUAGE plpgsql AS " +
                "\$\$ BEGIN RAISE EXCEPTION 'the test refuses this write'; END \$\$",
        )
        jdbc.execute(
            "CREATE TRIGGER google_sign_in_test_refuse_write BEFORE UPDATE ON users FOR EACH ROW " +
                "WHEN (OLD.email = '$email') EXECUTE FUNCTION google_sign_in_test_refuse_write()",
        )
        try {
            return block()
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS google_sign_in_test_refuse_write ON users")
            jdbc.execute("DROP FUNCTION IF EXISTS google_sign_in_test_refuse_write()")
        }
    }

    /**
     * A sign-in that fails on the portal's side once Spring has kept it — here the pre-hijack rule's
     * write, which the database refuses — leaves no session either. The request's context is cleared, the session ended,
     * and the browser's cookie authenticates no API call afterwards; the browser goes back to the sign-in page, which says
     * the sign-in failed. The account stays as it was.
     */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a sign-in that fails on the portal's side ends the session Spring saved it into`(output: CapturedOutput) {
        account(taken, password = "a password someone else set", verified = false)
        val request = browser()
        val session = request.session as MockHttpSession

        val outcome = withWritesRefused(taken) { runCatching { googleSignIn(taken, request = request) } }

        assertThat(apiCallWith(session)).describedAs("an API call with the session's cookie").isEqualTo(401)
        assertThat(session.isInvalid).describedAs("the session is ended").isTrue()
        assertThat(remaining).describedAs("the request's context is cleared").isNull()
        assertThat(outcome.getOrNull()).isEqualTo("$frontendUrl/login?error=sign_in_failed")
        val untouched = users.findByEmail(taken)!!
        assertThat(passwords.matches("a password someone else set", untouched.password)).isTrue()
        assertThat(untouched.emailVerifiedAt).isNull()
        assertThat(
            output.out,
        ).describedAs("the failure is logged as its message").contains("Google OAuth2 login of $taken failed: its session is ended")
    }

    /**
     * Spring saves Google's sign-in into the browser's session before the portal's handler has a say.
     * Every refusal undoes it — the request's context cleared, an empty one saved where Spring saved the sign-in, and the
     * session ended — so the cookie of a refused sign-in authenticates nothing afterwards.
     */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `every refused sign-in ends the session Spring saved it into`(output: CapturedOutput) {
        account(taken, password = null, verified = true).also { it.enabled = false }.let(users::save)
        val noEmail =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-no-email-$tag")
                .claim("email_verified", true)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build()
        val refusals =
            mapOf(
                "no_email" to { request: MockHttpServletRequest -> handled(noEmail, request) },
                "unverified" to { request: MockHttpServletRequest -> googleSignIn(newcomer, verified = false, request = request) },
                "google_not_authoritative" to { request: MockHttpServletRequest -> googleSignIn(newcomer, hostedDomain = null, request = request) },
                "domain_not_allowed" to { request: MockHttpServletRequest ->
                    googleSignIn("google-$tag@elsewhere.example", hostedDomain = "elsewhere.example", request = request)
                },
                "signup_closed" to
                    { request: MockHttpServletRequest -> googleSignIn(newcomer, hostedDomain = "elsewhere.example", request = request) },
                "disabled" to { request: MockHttpServletRequest -> googleSignIn(taken, request = request) },
            )

        refusals.forEach { (reason, signIn) ->
            val request = browser()
            val session = request.session as MockHttpSession

            assertThat(signIn(request)).describedAs(reason).isEqualTo("$frontendUrl/login?error=$reason")

            assertThat(session.isInvalid).describedAs("$reason: the session is ended").isTrue()
            assertThat(remaining).describedAs("$reason: the request's context is cleared").isNull()
        }
        assertThat(
            output.out,
        ).describedAs("a refusal is logged as its message").contains("Google OAuth2 login refused: Google has not verified $newcomer")
    }

    /**
     * A sign-in the portal takes keeps its session: a link the browser opens by itself (a download) is authenticated by it.
     * Its authorized client stays in that session, and nowhere else: it goes when the session ends.
     */
    @Test
    fun `a sign-in the portal takes keeps the session Spring saved it into`() {
        // A member already: the API call below needs an organization, which a Google sign-in joins nobody to.
        val user = account(member, password = null, verified = true)
        TenancyMembers(members, projectMembers, roles).join(user, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        val request = browser()
        val session = request.session as MockHttpSession

        signedIn(googleSignIn(member, request = request))

        assertThat(session.isInvalid).isFalse()
        assertThat(contextIn(session)?.authentication?.name).isEqualTo("google-$member")
        assertThat(apiCallWith(session)).describedAs("a download link with the session's cookie").isEqualTo(200)
        assertThat(authorizedClientLeft(request)).describedAs("in its session").isNotNull()
        assertThat(authorizedClientInMemory()).describedAs("in memory").isNull()
    }

    /**
     * Spring keeps a Google sign-in's authorized client before the portal's handler has a say. The portal
     * never calls Google with it, and keeps it in the browser's session: a refused or failed sign-in, whose session ends,
     * leaves none behind — not in its session, and not in memory, where Spring's default kept one for every Google account
     * that reached the callback, refused ones included, until a restart.
     */
    @Test
    fun `a refused or failed sign-in leaves no authorized client behind`() {
        account(taken, password = "a password someone else set", verified = false)
        val refused = browser()
        val failed = browser()

        assertThat(googleSignIn(newcomer, verified = false, request = refused)).isEqualTo("$frontendUrl/login?error=unverified")
        assertThat(authorizedClientLeft(refused)).describedAs("refused: in its session").isNull()
        assertThat(authorizedClientInMemory()).describedAs("refused: in memory").isNull()

        assertThat(withWritesRefused(taken) { googleSignIn(taken, request = failed) }).isEqualTo("$frontendUrl/login?error=sign_in_failed")
        assertThat(authorizedClientLeft(failed)).describedAs("failed: in its session").isNull()
        assertThat(authorizedClientInMemory()).describedAs("failed: in memory").isNull()
    }

    /**
     * The session a Google sign-in leaves remembers its account's credentials version, and stands only
     * while that is still the account's. A reset ends it, as it ends the portal's tokens, and closes the person's live
     * connections — the WebSockets [MemberAccessLost] closes.
     */
    @Test
    fun `a reset ends the session of a Google sign-in, and closes the person's live connections`() {
        val user = account(member, password = null, verified = true)
        TenancyMembers(members, projectMembers, roles).join(user, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        val request = browser()
        val session = request.session as MockHttpSession
        signedIn(googleSignIn(member, request = request))
        assertThat(apiCallWith(session)).describedAs("the session's cookie, before the reset").isEqualTo(200)
        events.clear()

        // A reset is for an address of no company domain: a company domain's link sets nothing.
        val seeded = platformValue(PlatformSettingKeys.COMPANY_DOMAINS)
        try {
            setPlatform(PlatformSettingKeys.COMPANY_DOMAINS, "[]")
            val link = emailTokens.issue(user.id!!, member, EmailTokenPurpose.RESET_PASSWORD).token
            passwordResetService.reset(link, "a brand new password", "client-${UUID.randomUUID()}")
        } finally {
            setPlatform(PlatformSettingKeys.COMPANY_DOMAINS, seeded)
        }

        assertThat(apiCallWith(session)).describedAs("the session's cookie, after the reset").isEqualTo(401)
        assertThat(events.stream(MemberAccessLost::class.java)).contains(MemberAccessLost(member))
    }

    /** The platform row of the sign-up mode set as an administrator's save would leave it, the cached value forgotten. */
    private fun setMode(mode: String) = setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)

    /** The platform row of [key] set as an administrator's save would leave it, the cached value forgotten. */
    private fun setPlatform(
        key: String,
        value: String,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }

    private companion object {
        /** Google's client registration, as the portal configures it. */
        const val GOOGLE = "google"
    }

    private fun platformValue(key: String): String =
        requireNotNull(
            jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL", String::class.java, key),
        )
}
