package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserIdentityRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.SignInAccounts
import com.synder.cruise.security.service.SignInMethodsService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import jakarta.servlet.http.Cookie
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.user.DefaultOAuth2User
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.context.ActiveProfiles

/**
 * GitHub's and Atlassian's sign-ins through the portal's own handler and the database: an account made or found
 * and linked, a linked service account found by its id whatever its address says now, Link in My Profile binding the
 * service account to the signed-in person's account — only from the browser that started it — and the session Spring kept
 * ended every time.
 */
@SpringBootTest(
    properties = [
        "spring.quartz.auto-startup=false",
        "cruise.sign-in.github.client-id=test-github-client",
        "cruise.sign-in.github.client-secret=test-github-secret",
        // An address outside the company domains (platform.company-domains: acme.example), which only Google signs into by itself.
        "app.allowed-email-domains=acme.example,partner.example",
    ],
)
@ActiveProfiles("test")
@Tag("integration")
class ProviderSignInIntegrationTest {
    @Autowired lateinit var handler: OAuth2AuthenticationSuccessHandler

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var identities: UserIdentityRepository

    @Autowired lateinit var signInMethodsService: SignInMethodsService

    @Autowired lateinit var intents: SignInIntents

    @Autowired lateinit var accounts: SignInAccounts

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Value("\${app.frontend-url:http://localhost:5173}")
    lateinit var frontendUrl: String

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val tag = UUID.randomUUID().toString().take(8)
    private val ada = "gh-ada-$tag@partner.example"
    private val bob = "gh-bob-$tag@partner.example"
    private val employee = "gh-employee-$tag@acme.example"
    private val githubId = "gh-$tag"

    @AfterEach
    fun tearDown() {
        setMode("CLOSED")
        listOf(ada, bob, employee).forEach { address -> users.findAllByEmailInAnyCase(address).forEach(users::delete) }
        SecurityContextHolder.clearContext()
    }

    private fun browser(): MockHttpServletRequest = MockHttpServletRequest().apply { setSession(MockHttpSession()) }

    private fun account(email: String): User =
        users.save(User(email = email, password = null, authProvider = AuthProvider.GOOGLE, emailVerifiedAt = Instant.now()))

    /** GitHub's sign-in of [id] with the verified primary address [email], as Spring hands it over; answers the redirect. */
    private fun githubSignIn(
        email: String?,
        id: String = githubId,
        request: MockHttpServletRequest = browser(),
    ): String {
        val attributes = mutableMapOf<String, Any>("id" to id, "login" to "ada-$tag", "name" to "Ada Lovelace")
        email?.let { attributes[ProviderProfile.GITHUB_VERIFIED_EMAIL] = it }
        return handled(SignInProvider.GITHUB, DefaultOAuth2User(listOf(SimpleGrantedAuthority("OAUTH2_USER")), attributes, "id"), request)
    }

    private fun handled(
        provider: SignInProvider,
        user: DefaultOAuth2User,
        request: MockHttpServletRequest,
    ): String {
        val signIn = OAuth2AuthenticationToken(user, user.authorities, provider.registrationId)
        val response = MockHttpServletResponse()
        val context = SecurityContextImpl(signIn)
        SecurityContextHolder.setContext(context)
        HttpSessionSecurityContextRepository().saveContext(context, request, response)
        handler.onAuthenticationSuccess(request, response, signIn)
        return requireNotNull(response.redirectedUrl)
    }

    @Test
    fun `a first GitHub sign-in of a new address makes a GitHub account linked to it, and ends the session`() {
        setMode("OPEN")
        val request = browser()
        val session = request.session as MockHttpSession

        assertThat(githubSignIn(ada, request = request)).startsWith("$frontendUrl/oauth2/callback?code=")

        val made = users.findByEmail(ada)!!
        assertThat(made.authProvider).isEqualTo(AuthProvider.GITHUB)
        assertThat(made.emailVerifiedAt).isNotNull()
        assertThat(made.firstName).isEqualTo("Ada")
        val link = identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)!!
        assertThat(link.userId).isEqualTo(made.id)
        assertThat(link.name).isEqualTo("ada-$tag")
        assertThat(session.isInvalid).describedAs("nothing of the sign-in stays in the session").isTrue()
    }

    @Test
    fun `while sign-up is closed, a GitHub address of nobody makes no account`() {
        assertThat(githubSignIn(ada)).isEqualTo("$frontendUrl/login?error=signup_closed&provider=github")
        assertThat(users.findByEmail(ada)).isNull()
    }

    @Test
    fun `GitHub's verified address of an account links it, and the linked id signs in whatever address GitHub says later`() {
        val account = account(ada)

        assertThat(githubSignIn(ada)).startsWith("$frontendUrl/oauth2/callback?code=")
        assertThat(identities.findByUserIdAndProvider(account.id!!, SignInProvider.GITHUB)!!.subject).isEqualTo(githubId)

        assertThat(githubSignIn("ada.personal-$tag@partner.example")).startsWith("$frontendUrl/oauth2/callback?code=")
        assertThat(users.findByEmail("ada.personal-$tag@partner.example")).describedAs("no second account").isNull()
    }

    @Test
    fun `GitHub without a verified primary address reaches nothing`() {
        account(ada)

        assertThat(githubSignIn(null)).isEqualTo("$frontendUrl/login?error=github_unverified&provider=github")
        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)).isNull()
    }

    /** Link in My Profile started by [email] in [request]'s browser: the code kept in its session, the nonce in its cookie. */
    private fun startLink(
        email: String,
        request: MockHttpServletRequest,
        withCookie: Boolean = true,
    ) {
        val response = MockHttpServletResponse()
        val path = signInMethodsService.startLink(email, SignInProvider.GITHUB, request, response)
        val code = path.substringAfter("link=")
        request.setParameter(SignInIntents.LINK_PARAMETER, code)
        intents.keepLinkCode(request, SignInProvider.GITHUB.registrationId)
        request.removeParameter(SignInIntents.LINK_PARAMETER)
        if (withCookie) request.setCookies(response.getCookie("cruise_sign_in_link")!!.let { Cookie(it.name, it.value) })
    }

    @Test
    fun `Link in My Profile binds the GitHub account to the person's own account, whatever its address, and signs nobody in`() {
        val account = account(ada)
        val request = browser()
        startLink(ada, request)

        assertThat(githubSignIn("someone.else-$tag@partner.example", request = request)).isEqualTo("$frontendUrl/?signInMethods=github")

        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)!!.userId).isEqualTo(account.id)
        assertThat(users.findByEmail("someone.else-$tag@partner.example")).isNull()
    }

    @Test
    fun `Link in My Profile opens nothing from a browser without its cookie`() {
        account(ada)
        val request = browser()
        startLink(ada, request, withCookie = false)

        assertThat(githubSignIn(ada, request = request)).isEqualTo("$frontendUrl/?signInMethods=github&linkError=link_expired")
        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)).isNull()
    }

    @Test
    fun `a GitHub account linked to one person cannot be linked to another, and an account's links go with it`() {
        val first = account(ada)
        githubSignIn(ada)
        account(bob)
        val request = browser()
        startLink(bob, request)

        assertThat(githubSignIn(ada, request = request)).isEqualTo("$frontendUrl/?signInMethods=github&linkError=identity_taken")
        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)!!.userId).isEqualTo(first.id)

        users.delete(users.findByEmail(ada)!!)
        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)).isNull()
    }

    @Test
    fun `a company domain's address signs in with GitHub only once linked from My Profile`() {
        val account = account(employee)

        assertThat(githubSignIn(employee)).isEqualTo("$frontendUrl/login?error=use_google&provider=github")
        assertThat(identities.findByProviderAndSubject(SignInProvider.GITHUB, githubId)).isNull()

        val request = browser()
        startLink(employee, request)
        assertThat(githubSignIn(employee, request = request)).isEqualTo("$frontendUrl/?signInMethods=github")
        assertThat(githubSignIn(employee)).startsWith("$frontendUrl/oauth2/callback?code=")
        assertThat(identities.findByUserIdAndProvider(account.id!!, SignInProvider.GITHUB)).isNotNull()
    }

    @Test
    fun `an owner taking over an unconfirmed account drops the service links whoever held it made`() {
        val held = users.save(User(email = ada, password = "someone else's hash", authProvider = AuthProvider.LOCAL, emailVerifiedAt = null))
        identities.saveAndFlush(
            UserIdentity(userId = held.id!!, provider = SignInProvider.GITHUB, subject = githubId, name = "holder"),
        )

        accounts.confirmAddress(users.findByEmail(ada)!!, "Google")

        assertThat(identities.findByUserId(held.id!!)).isEmpty()
        assertThat(users.findByEmail(ada)!!.password).isNull()
    }

    @Test
    fun `Atlassian's sign-in cannot wait for a mailed link while the portal sends no email`() {
        account(ada)
        val atlassian =
            DefaultOAuth2User(
                listOf(SimpleGrantedAuthority("OAUTH2_USER")),
                mapOf("account_id" to "557058:$tag", "email" to ada, "name" to "Ada"),
                "account_id",
            )

        assertThat(handled(SignInProvider.ATLASSIAN, atlassian, browser()))
            .isEqualTo("$frontendUrl/login?error=${ProviderSignIn.CANNOT_CONFIRM_EMAIL}&provider=atlassian")
        assertThat(identities.findByProviderAndSubject(SignInProvider.ATLASSIAN, "557058:$tag")).isNull()
    }

    private fun setMode(mode: String) {
        jdbc.update(
            "UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
            mode,
            PlatformSettingKeys.SIGNUP_MODE,
        )
        settings.evict()
    }
}
