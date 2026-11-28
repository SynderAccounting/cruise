package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.email.CapturingEmailSender
import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.OAuth2AuthenticationSuccessHandler
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.refreshTokenOf
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/**
 * "Forgot password?" and the reset link: the link goes to
 * an account of the address typed and to nobody else, sets the password, ends every token made before it, and confirms the
 * address. Messages reach [CapturingEmailSender]. Addresses and client addresses are each test's own, as the limits are
 * the context's. A company domain's address gets no link at all, only the way in with Google; this context lets in
 * acme.example alone, so the tests run with the company domains emptied unless they say otherwise.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class PasswordResetIntegrationTest {
    @Autowired lateinit var passwordResetService: PasswordResetService

    @Autowired lateinit var google: OAuth2AuthenticationSuccessHandler

    @Autowired lateinit var authService: AuthService

    @Autowired lateinit var jwt: JwtTokenProvider

    @Autowired lateinit var accessTokens: AccessTokenAuthenticator

    @Autowired lateinit var emailTokens: EmailTokens

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var capture: CapturingEmailSender

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val tag = UUID.randomUUID().toString().take(8)
    private val kate = "reset-kate-$tag@acme.example"
    private val googler = "reset-google-$tag@acme.example"
    private val nobody = "reset-nobody-$tag@acme.example"

    /** The company domains as seeded, put back after each test. */
    private lateinit var companyDomains: String

    @BeforeEach
    fun sendingOn() {
        set(PlatformSettingKeys.EMAIL_ENABLED, "true")
        set(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtp.example.com")
        companyDomains =
            requireNotNull(
                jdbc.queryForObject(
                    "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                    String::class.java,
                    PlatformSettingKeys.COMPANY_DOMAINS,
                ),
            )
        set(PlatformSettingKeys.COMPANY_DOMAINS, "[]")
    }

    @AfterEach
    fun tearDown() {
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)
        set(PlatformSettingKeys.EMAIL_ENABLED, "false")
        set(PlatformSettingKeys.EMAIL_SMTP_HOST, "")
        listOf(kate, googler, nobody).forEach { address ->
            users.findAllByEmailInAnyCase(address).forEach(users::delete)
            capture.forget(address)
        }
    }

    private fun client() = "client-${UUID.randomUUID()}"

    private fun account(
        email: String,
        password: String? = "an old password of hers",
        provider: AuthProvider = AuthProvider.LOCAL,
        verified: Boolean = true,
    ): User {
        val user =
            User(
                email = email,
                password = password?.let(passwords::encode),
                authProvider = provider,
                emailVerifiedAt = if (verified) Instant.now() else null,
            )
        user.roles.add(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(user)
    }

    /** The token of the one reset link sent to [email] so far. */
    private fun linkTo(email: String): String {
        val sent = capture.awaitSentTo(email).single()
        assertThat(sent.message.subject).isEqualTo("Reset your Cruise password")
        return requireNotNull(sent.message.link).substringAfter("/reset-password#token=")
    }

    private fun refusal(call: () -> Unit): AccountRefusal {
        val thrown = runCatching(call).exceptionOrNull()
        assertThat(thrown).isInstanceOf(AccountRefusal::class.java)
        return thrown as AccountRefusal
    }

    /**
     * Google signs [address] in, verified, from the company's Workspace (`hd` acme.example) — through the portal's own handler, as
     * a browser's sign-in reaches it; answers where the browser is sent.
     */
    private fun googleSignIn(address: String): String {
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-$address")
                .claim("email", address)
                .claim("email_verified", true)
                .claim("hd", "acme.example")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build()
        val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
        val response = MockHttpServletResponse()
        google.onAuthenticationSuccess(
            MockHttpServletRequest(),
            response,
            OAuth2AuthenticationToken(DefaultOidcUser(authorities, idToken), authorities, "google"),
        )
        return requireNotNull(response.redirectedUrl)
    }

    @Test
    fun `a reset link goes to an account of the address typed in any case, and to nobody else`() {
        account(kate)

        passwordResetService.forgot(kate.uppercase(), client())
        passwordResetService.forgot(nobody, client())

        linkTo(kate)
        assertThat(capture.awaitSentTo(nobody, within = Duration.ofMillis(500))).isEmpty()
        val rows = jdbc.queryForList("SELECT purpose FROM user_email_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = ?", kate)
        assertThat(rows.map { it["purpose"] }).containsExactly("RESET_PASSWORD")
    }

    @Test
    fun `the link sets the password and ends every token made before it, and the account's other links with them`() {
        val user = account(kate)
        val oldAccess = jwt.accessTokenOf(kate, users)
        val oldRefresh = jwt.refreshTokenOf(kate, users)
        val before = users.findByEmail(kate)!!.credentialsVersion
        passwordResetService.forgot(kate, client())
        val link = linkTo(kate)
        val other = emailTokens.issue(user.id!!, kate, EmailTokenPurpose.RESET_PASSWORD).token

        assertThat(passwordResetService.reset(link, "a brand new password", client())).isEqualTo(kate)

        val changed = users.findByEmail(kate)!!
        assertThat(passwords.matches("a brand new password", changed.password)).isTrue()
        assertThat(changed.credentialsVersion).isEqualTo(before + 1)
        assertThat(changed.credentialsChangedAt).isNotNull()
        assertThatThrownBy { authService.refresh(RefreshTokenRequest(oldRefresh)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(accessTokens.userOf("Bearer $oldAccess")).describedAs("an access token made before").isNull()
        assertThat(refusal { passwordResetService.reset(other, "another new password", client()) }.code).isEqualTo("TOKEN_EXPIRED")
        val signedIn = authService.login(LoginRequest(email = kate, password = "a brand new password"))
        assertThat(accessTokens.userOf("Bearer ${signedIn.accessToken}")?.username).isEqualTo(kate)
        assertThat(jwt.getEmailFromToken(authService.refresh(RefreshTokenRequest(signedIn.refreshToken)).accessToken)).isEqualTo(kate)
    }

    /**
     * A token made from the account as it was before the reset — in the reset's second, or while its
     * transaction was still open, as a refresh racing it would make one — is refused once the reset is done. One made right
     * after the reset from the account as it was stands for exactly that: made in the reset's second or later, it stood
     * under the second-precision rule of before.
     */
    @Test
    fun `a token made from the account as it was before a reset, in the reset's second, is refused after it`() {
        account(kate)
        val before = users.findByEmail(kate)!!.credentialsVersion
        passwordResetService.forgot(kate, client())
        passwordResetService.reset(linkTo(kate), "a brand new password", client())

        val asBefore = jwt.generateAccessToken(kate, credentialsVersion = before)

        val changed = users.findByEmail(kate)!!
        assertThat(changed.credentialsVersion).isEqualTo(before + 1)
        assertThat(jwt.issuedAt(asBefore)!!.epochSecond).isGreaterThanOrEqualTo(changed.credentialsChangedAt!!.epochSecond)
        assertThat(accessTokens.userOf("Bearer $asBefore")).isNull()
        assertThatThrownBy { authService.refresh(RefreshTokenRequest(jwt.generateRefreshToken(kate, credentialsVersion = before))) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    /**
     * A reset writes the password, the change and the confirmation alone. A disable and a rename that land after
     * it read the account — simulated by changing the row behind the account it has read — stand.
     */
    @Test
    fun `a reset writes only its own columns, so an account disabled meanwhile stays disabled`() {
        val user = account(kate)
        passwordResetService.forgot(kate, client())
        val link = linkTo(kate)

        TransactionTemplate(transactionManager).executeWithoutResult {
            users.findById(user.id!!)
            jdbc.update("UPDATE users SET enabled = false, first_name = 'Renamed' WHERE id = ?", user.id)
            passwordResetService.reset(link, "a brand new password", client())
        }

        val after = users.findById(user.id!!).get()
        assertThat(after.enabled).isFalse()
        assertThat(after.firstName).isEqualTo("Renamed")
        assertThat(passwords.matches("a brand new password", after.password)).isTrue()
        assertThat(after.credentialsChangedAt).isNotNull()
    }

    /**
     * A request that read the account before a reset and saves it after — a profile saved, a manager's rename, a switch on
     * the account — writes the columns it changed and no other (`@DynamicUpdate`): never the password hash or the version
     * it read, which would undo the reset and revive every token the reset ended.
     */
    @Test
    fun `a save of the account read before a reset writes its own change, and leaves the reset's password and version`() {
        val user = account(kate)
        val before = users.findByEmail(kate)!!.credentialsVersion
        val reset = TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

        TransactionTemplate(transactionManager).executeWithoutResult {
            val read = users.findById(user.id!!).get()
            reset.executeWithoutResult { users.changePassword(user.id!!, requireNotNull(passwords.encode("a brand new password")), Instant.now()) }
            read.firstName = "Renamed"
            users.save(read)
        }

        val after = users.findById(user.id!!).get()
        assertThat(after.firstName).isEqualTo("Renamed")
        assertThat(passwords.matches("a brand new password", after.password)).describedAs("the reset's password").isTrue()
        assertThat(after.credentialsVersion).isEqualTo(before + 1)
    }

    @Test
    fun `a password the rules refuse keeps the link, and a used, expired or unknown link is refused`() {
        val user = account(kate)
        passwordResetService.forgot(kate, client())
        val link = linkTo(kate)

        assertThatThrownBy { passwordResetService.reset(link, "too short", client()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(passwordResetService.reset(link, "long enough password", client())).isEqualTo(kate)
        assertThat(refusal { passwordResetService.reset(link, "long enough password 2", client()) }.code).isEqualTo("TOKEN_EXPIRED")
        val expired = emailTokens.issue(user.id!!, kate, EmailTokenPurpose.RESET_PASSWORD).token
        jdbc.update("UPDATE user_email_tokens SET expires_at = now() - interval '1 second' WHERE token_hash = ?", EmailTokens.hashOf(expired))
        assertThat(refusal { passwordResetService.reset(expired, "long enough password 3", client()) }.code).isEqualTo("TOKEN_EXPIRED")
        assertThat(refusal { passwordResetService.reset("not-a-token", "long enough password 4", client()) }.code).isEqualTo("TOKEN_INVALID")
    }

    /**
     * Nor does a reset link set the password of a company domain's account — one mailed while its
     * domain was not listed, say, to an account "Add person" made for a group's address. Used once the domain is listed,
     * it is answered as a link that cannot be used, pointing to Google, and changes nothing.
     */
    @Test
    fun `a reset link never sets the password of a company domain's account - it is refused, pointing to Google`() {
        account(kate, verified = false)
        val before = users.findByEmail(kate)!!
        passwordResetService.forgot(kate, client())
        val link = linkTo(kate)
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)

        val refused = refusal { passwordResetService.reset(link, "a brand new password", client()) }

        assertThat(refused.code).isEqualTo("USE_GOOGLE")
        assertThat(refused.status).isEqualTo(HttpStatus.GONE)
        val after = users.findByEmail(kate)!!
        assertThat(passwords.matches("an old password of hers", after.password)).isTrue()
        assertThat(after.credentialsVersion).isEqualTo(before.credentialsVersion)
        assertThat(after.emailVerifiedAt).isNull()
    }

    /**
     * A company domain's people are their Google Workspace's, and sign in with Google; a mailbox an
     * outsider can read — a group's, a helpdesk's — must not be able to set their password. Forgot password mails them no
     * link and no token but the way in with Google, and does so with an account or without: nothing tells them apart.
     */
    @Test
    fun `a company domain's address gets no reset link but the way in with Google, with an account or without`() {
        account(kate)
        set(PlatformSettingKeys.COMPANY_DOMAINS, """["acme.example"]""")

        passwordResetService.forgot(kate.uppercase(), client())
        passwordResetService.forgot(nobody, client())

        for (address in listOf(kate, nobody)) {
            val sent = capture.awaitSentTo(address).single()
            assertThat(sent.message.subject).isEqualTo("Sign in to Cruise with Google")
            assertThat(sent.message.link).isNull()
        }
        assertThat(
            jdbc.queryForObject("SELECT count(*) FROM user_email_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = ?", Int::class.java, kate),
        ).isZero()
    }

    /**
     * A Google-only account may set a password this way; the mailbox proves the address too — and joins
     * nothing, as a mailed link never does — nor does the owner's next Google sign-in from the Workspace,
     * which leaves the password the link set as it is. Its domain is no company domain while the link is asked for — a
     * company domain's address gets none — and is listed by the time Google signs it in.
     */
    @Test
    fun `a Google account not confirmed yet sets a password, signs in with it, and is confirmed - joining nothing, Google either`() {
        val user = account(googler, password = null, provider = AuthProvider.GOOGLE, verified = false)
        passwordResetService.forgot(googler, client())

        passwordResetService.reset(linkTo(googler), "a password of my own", client())
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)

        val changed = users.findByEmail(googler)!!
        assertThat(changed.emailVerifiedAt).isNotNull()
        assertThat(changed.authProvider).isEqualTo(AuthProvider.GOOGLE)
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("a mailed link joins no organization").isNull()
        assertThat(jwt.getEmailFromToken(authService.login(LoginRequest(email = googler, password = "a password of my own")).accessToken))
            .isEqualTo(googler)

        assertThat(googleSignIn(googler)).contains("/oauth2/callback?code=")
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("a Google sign-in joins no organization either").isNull()
        assertThat(users.findByEmail(googler)!!.credentialsVersion).describedAs("the password stands").isEqualTo(changed.credentialsVersion)
    }

    /** The platform row of [key] set as an administrator's save would leave it, the cached value forgotten. */
    private fun set(
        key: String,
        value: String,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }
}
