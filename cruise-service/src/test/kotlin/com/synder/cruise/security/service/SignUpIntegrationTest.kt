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
import com.synder.cruise.security.dto.SignUpRequest
import com.synder.cruise.security.dto.VerifyEmailResponse
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.shared.exception.TooManyRequestsException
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
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The sign-up form and its confirmation link, with the sign-up mode
 * INVITE_ONLY unless a test says otherwise: the form makes an account with no password, and
 * the link's page sets the one its mailbox's owner chooses. A company domain's address is its Google Workspace's alone: the
 * form makes it no account and no link sets its password. This context lets in acme.example alone, so the tests run with the
 * company domains emptied unless they say otherwise. Messages reach [CapturingEmailSender], never a server. The limits are
 * one bean for the whole context: every call comes from a client address of its own, and every test types addresses of its
 * own.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SignUpIntegrationTest {
    @Autowired lateinit var signUpService: SignUpService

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

    /** Addresses of this test's own: the limits count per address across the whole context, whatever test calls. */
    private val tag = UUID.randomUUID().toString().take(8)
    private val newcomer = "signup-newcomer-$tag@acme.example"
    private val known = "signup-known-$tag@acme.example"
    private val nobody = "signup-nobody-$tag@acme.example"
    private val outsider = "signup-outsider-$tag@gmail.example"

    /** The password the mailbox's owner chooses on the link's page. */
    private val chosen = "correct horse battery"

    /** The company domains as seeded, put back after each test. */
    private lateinit var companyDomains: String

    @BeforeEach
    fun open() {
        set(PlatformSettingKeys.SIGNUP_MODE, "INVITE_ONLY")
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
    fun close() {
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)
        set(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        set(PlatformSettingKeys.EMAIL_ENABLED, "false")
        set(PlatformSettingKeys.EMAIL_SMTP_HOST, "")
        listOf(newcomer, known, nobody, outsider).forEach { address ->
            users.findAllByEmailInAnyCase(address).forEach(users::delete)
            capture.forget(address)
        }
    }

    private fun client() = "client-${UUID.randomUUID()}"

    private fun signUp(
        email: String,
        name: String = "Jordan  Ellis",
    ) = signUpService.signUp(SignUpRequest(name = name, email = email), client())

    private fun tokenOf(sent: CapturingEmailSender.Sent) = requireNotNull(sent.message.link).substringAfter("/verify-email#token=")

    /** Whether [password] signs [email] in. */
    private fun signsIn(
        email: String,
        password: String,
    ): Boolean =
        runCatching { authService.login(LoginRequest(email = email, password = password)) }
            .onFailure { assertThat(it).describedAs("a refused sign-in").isInstanceOf(AuthenticationException::class.java) }
            .isSuccess

    /** An account of [email] as "Add person" makes one: a password the manager typed, the address not confirmed. */
    private fun addedByManager(
        email: String,
        password: String,
    ): User {
        val user = User(email = email, password = passwords.encode(password), authProvider = AuthProvider.LOCAL)
        user.roles.add(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(user)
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

    private fun tokensOf(email: String): Int =
        jdbc.queryForObject("SELECT count(*) FROM user_email_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = ?", Int::class.java, email)!!

    private fun refusal(call: () -> Unit): AccountRefusal {
        val thrown = runCatching(call).exceptionOrNull()
        assertThat(thrown).isInstanceOf(AccountRefusal::class.java)
        return thrown as AccountRefusal
    }

    @Test
    fun `while sign-up is CLOSED, the form is refused and no account is made`() {
        set(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")

        val refused = refusal { signUp(newcomer) }

        assertThat(refused.code).isEqualTo("SIGNUP_CLOSED")
        assertThat(refused.status).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(users.findAllByEmailInAnyCase(newcomer)).isEmpty()
    }

    @Test
    fun `a new address becomes an unverified LOCAL account with no password, one link kept as its hash only, and joins nothing`() {
        val answered = signUp("  ${newcomer.uppercase()} ")

        assertThat(answered).isEqualTo(newcomer)
        val user = users.findByEmail(newcomer)!!
        assertThat(user.authProvider).isEqualTo(AuthProvider.LOCAL)
        assertThat(user.enabled).isTrue()
        assertThat(user.emailVerifiedAt).isNull()
        assertThat(user.firstName to user.lastName).isEqualTo("Jordan" to "Ellis")
        assertThat(user.roles.map { it.name }).containsExactly(Roles.USER)
        assertThat(user.password).describedAs("its link sets one").isNull()
        val sent = capture.awaitSentTo(newcomer).single()
        assertThat(sent.message.subject).isEqualTo("Confirm your email for Cruise")
        assertThat(sent.message.text).describedAs("never the name typed").startsWith("Hello,\n").doesNotContain("Jordan")
        val token = tokenOf(sent)
        val rows = jdbc.queryForList("SELECT token_hash, purpose FROM user_email_tokens WHERE user_id = ?", user.id)
        assertThat(rows).hasSize(1)
        assertThat(rows.single()["purpose"]).isEqualTo("VERIFY_EMAIL")
        assertThat(rows.single()["token_hash"]).isEqualTo(EmailTokens.hashOf(token)).isNotEqualTo(token)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull()).describedAs("signing up joins nothing").isNull()
    }

    @Test
    fun `an address that has an account, in another case, changes nothing and is told so - with the same answer`() {
        users.save(User(email = known, password = passwords.encode("an older password"), authProvider = AuthProvider.LOCAL))

        val answered = signUp(known.uppercase())

        assertThat(answered).isEqualTo(known)
        assertThat(users.findAllByEmailInAnyCase(known).map { it.email }).containsExactly(known)
        assertThat(passwords.matches("an older password", users.findByEmail(known)!!.password)).isTrue()
        val sent = capture.awaitSentTo(known).single()
        assertThat(sent.message.subject).isEqualTo("You already have a Cruise account")
        assertThat(sent.message.link).isNull()
        assertThat(tokensOf(known)).isZero()
    }

    @Test
    fun `an address the portal does not admit is refused`() {
        assertThat(refusal { signUp(outsider) }.code).isEqualTo("DOMAIN_NOT_ALLOWED")

        assertThat(users.findAllByEmailInAnyCase(outsider)).isEmpty()
    }

    /**
     * A mailed link proves only that someone reads the mailbox, which an outsider may: an address it
     * confirms joins nothing. Nor does its owner's Google sign-in from the domain's Workspace once the domain is a company
     * domain: its people come into an organization by invitation, and the password the link set stays theirs.
     */
    @Test
    fun `the link's page confirms the address with the password chosen there, once - joining nothing, nor does a Google sign-in`() {
        signUp(newcomer)
        val token = tokenOf(capture.awaitSentTo(newcomer).single())
        val user = users.findByEmail(newcomer)!!

        val first = signUpService.verify(token, chosen, client())
        val again = signUpService.verify(token, "a password of a second try", client())

        assertThat(first).isEqualTo(VerifyEmailResponse("VERIFIED", newcomer))
        assertThat(again).describedAs("the link is spent").isEqualTo(VerifyEmailResponse("ALREADY_VERIFIED", newcomer))
        val confirmed = users.findByEmail(newcomer)!!
        assertThat(confirmed.emailVerifiedAt).isNotNull()
        assertThat(passwords.matches(chosen, confirmed.password)).isTrue()
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("a mailed link joins no organization").isNull()
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)

        assertThat(googleSignIn(newcomer)).contains("/oauth2/callback?code=")
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("a Google sign-in joins no organization either").isNull()
        assertThat(signsIn(newcomer, chosen)).describedAs("the password the link set").isTrue()
    }

    /** Whoever typed the address in chooses nothing — the password is the mailbox owner's, and only theirs works. */
    @Test
    fun `a stranger's sign-up sets no password - the mailbox's owner chooses it, and only that one signs in`() {
        signUp(newcomer, name = "Someone Else")
        assertThat(signsIn(newcomer, "a guess of the stranger's")).describedAs("before the link: no password at all").isFalse()

        signUpService.verify(tokenOf(capture.awaitSentTo(newcomer).single()), chosen, client())

        assertThat(signsIn(newcomer, chosen)).isTrue()
        assertThat(signsIn(newcomer, "a guess of the stranger's")).isFalse()
    }

    /**
     * An account "Add person" made — the manager's password, the address unconfirmed — takes the owner's, and the old one
     * ends: outside the company domains, whose accounts are their Workspaces' alone (the tests below).
     */
    @Test
    fun `an account someone else gave a password takes the one the mailbox's owner chooses, and the sessions of the old one end`() {
        addedByManager(known, "the manager's password")
        val before = jwt.accessTokenOf(known, users)
        signUpService.resend(known)

        assertThat(signUpService.verify(tokenOf(capture.awaitSentTo(known).single()), chosen, client()).status).isEqualTo("VERIFIED")

        assertThat(signsIn(known, chosen)).isTrue()
        assertThat(signsIn(known, "the manager's password")).isFalse()
        assertThat(accessTokens.userOf("Bearer $before")).describedAs("a session of the old password").isNull()
    }

    /**
     * A company domain's address is its Google Workspace's alone. The form makes it no account — new or
     * known, the answer is the one a known address gets — and mails a hint to continue with Google, which carries no link
     * that sets anything.
     */
    @Test
    fun `a company domain's address gets no account by the form, the answer a known address gets, and a hint to use Google`() {
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)
        users.save(User(email = known, password = passwords.encode("an older password"), authProvider = AuthProvider.LOCAL))

        assertThat(signUp(newcomer)).isEqualTo(newcomer)
        assertThat(signUp(known.uppercase())).isEqualTo(known)

        assertThat(users.findAllByEmailInAnyCase(newcomer)).describedAs("no account").isEmpty()
        assertThat(passwords.matches("an older password", users.findByEmail(known)!!.password)).isTrue()
        for (address in listOf(newcomer, known)) {
            val sent = capture.awaitSentTo(address).single()
            assertThat(sent.message.subject).describedAs(address).isEqualTo("Sign in to Cruise with Google")
            assertThat(sent.message.link).describedAs(address).isNull()
            assertThat(sent.message.text).describedAs(address).contains("Workspace").doesNotContain("forgot-password")
        }
        assertThat(tokensOf(known)).isZero()
    }

    /** Nor does a company domain's address get a new confirmation link — the answer is the same. */
    @Test
    fun `a company domain's address gets no new confirmation link`() {
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)
        addedByManager(known, "the manager's password")

        signUpService.resend(known)

        assertThat(capture.awaitSentTo(known, within = Duration.ofMillis(500))).isEmpty()
        assertThat(tokensOf(known)).isZero()
    }

    /**
     * A link never sets the password of a company domain's account — say one mailed before the domain was
     * listed, to an account "Add person" made for a group's address, which nobody confirms with Google. It is answered as a
     * link that cannot be used, pointing to Google, and changes nothing.
     */
    @Test
    fun `a link never sets the password of a company domain's account - it is refused, pointing to Google`() {
        val user = addedByManager(known, "the manager's password")
        val token = emailTokens.issue(user.id!!, known, EmailTokenPurpose.VERIFY_EMAIL).token
        set(PlatformSettingKeys.COMPANY_DOMAINS, companyDomains)

        val refused = refusal { signUpService.verify(token, chosen, client()) }

        assertThat(refused.code).isEqualTo("USE_GOOGLE")
        assertThat(refused.status).isEqualTo(HttpStatus.GONE)
        val after = users.findByEmail(known)!!
        assertThat(passwords.matches("the manager's password", after.password)).isTrue()
        assertThat(after.emailVerifiedAt).isNull()
    }

    /** A confirmed address's password is its owner's already: a link's page changes nothing of it. */
    @Test
    fun `an account whose address is confirmed keeps its password, whatever a link's page is sent`() {
        val user = addedByManager(known, "my own password")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE id = ?", user.id)
        val token = emailTokens.issue(user.id!!, known, EmailTokenPurpose.VERIFY_EMAIL).token

        assertThat(signUpService.verify(token, chosen, client())).isEqualTo(VerifyEmailResponse("ALREADY_VERIFIED", known))

        val kept = users.findByEmail(known)!!
        assertThat(passwords.matches("my own password", kept.password)).isTrue()
        assertThat(kept.credentialsChangedAt).isNull()
    }

    /**
     * The page's request writes the password and the confirmation alone. A disable and a rename that land after
     * it read the account — simulated by changing the row behind the account it has read — stand.
     */
    @Test
    fun `the link's page writes only the password and the confirmation, so an account disabled meanwhile stays disabled`() {
        signUp(newcomer)
        val token = tokenOf(capture.awaitSentTo(newcomer).single())
        val id = users.findByEmail(newcomer)!!.id!!

        TransactionTemplate(transactionManager).executeWithoutResult {
            users.findById(id)
            jdbc.update("UPDATE users SET enabled = false, first_name = 'Renamed' WHERE id = ?", id)
            signUpService.verify(token, chosen, client())
        }

        val after = users.findById(id).get()
        assertThat(after.enabled).isFalse()
        assertThat(after.firstName).isEqualTo("Renamed")
        assertThat(after.emailVerifiedAt).isNotNull()
        assertThat(passwords.matches(chosen, after.password)).isTrue()
    }

    @Test
    fun `a password the rules refuse keeps the link`() {
        signUp(newcomer)
        val token = tokenOf(capture.awaitSentTo(newcomer).single())

        assertThatThrownBy { signUpService.verify(token, "too short", client()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { signUpService.verify(token, "é".repeat(40), client()) }
            .describedAs("more bytes than bcrypt reads")
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(users.findByEmail(newcomer)!!.emailVerifiedAt).isNull()
        assertThat(signUpService.verify(token, chosen, client()).status).isEqualTo("VERIFIED")
    }

    @Test
    fun `an expired link is refused while the address is not confirmed, and a token of no link is not valid`() {
        signUp(newcomer)
        val token = tokenOf(capture.awaitSentTo(newcomer).single())
        jdbc.update("UPDATE user_email_tokens SET expires_at = now() - interval '1 second' WHERE token_hash = ?", EmailTokens.hashOf(token))

        val expired = refusal { signUpService.verify(token, chosen, client()) }
        val invalid = refusal { signUpService.verify("not-a-token", chosen, client()) }

        assertThat(expired.code).isEqualTo("TOKEN_EXPIRED")
        assertThat(expired.status).isEqualTo(HttpStatus.GONE)
        assertThat(invalid.code).isEqualTo("TOKEN_INVALID")
        assertThat(invalid.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(users.findByEmail(newcomer)!!.emailVerifiedAt).isNull()
    }

    @Test
    fun `a new link spends the older one, and a confirmed or unknown address gets none`() {
        signUp(newcomer)
        val first = tokenOf(capture.awaitSentTo(newcomer).single())
        users.save(User(email = known, authProvider = AuthProvider.LOCAL, emailVerifiedAt = Instant.now()))

        signUpService.resend(newcomer.uppercase())
        signUpService.resend(known)
        signUpService.resend(nobody)

        val second = tokenOf(capture.awaitSentTo(newcomer, count = 2)[1])
        assertThat(refusal { signUpService.verify(first, chosen, client()) }.code).isEqualTo("TOKEN_EXPIRED")
        assertThat(signUpService.verify(second, chosen, client()).status).isEqualTo("VERIFIED")
        assertThat(capture.awaitSentTo(known, within = Duration.ofMillis(500))).isEmpty()
        assertThat(capture.sentTo(nobody)).isEmpty()
    }

    /**
     * A message's link reaches the log only when `cruise.email.log-links` is set — an opt-in no test context
     * sets, as no server does; a profile name never turns it on.
     */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `with email delivery off, the answer is the same, the link is kept, and the log says so without the link`(output: CapturedOutput) {
        set(PlatformSettingKeys.EMAIL_ENABLED, "false")

        assertThat(signUp(newcomer)).isEqualTo(newcomer)

        assertThat(capture.awaitSentTo(newcomer, within = Duration.ofMillis(500))).isEmpty()
        assertThat(tokensOf(newcomer)).isEqualTo(1)
        val line = output.out.lines().single { "Email to $newcomer not sent" in it }
        assertThat(line).contains("email delivery is off").doesNotContain("its link").doesNotContain("token")
    }

    /**
     * Whatever else the database refuses, the answer is the known address's — never a 500 that only a new
     * address could get. A NUL in the name, which the form's own check refuses (`AccountEndpointsIntegrationTest`), sent
     * past it here: PostgreSQL keeps no NUL in text.
     */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a sign-up the database refuses for anything but its address is logged, and answered as a known address is`(output: CapturedOutput) {
        val answered = signUpService.signUp(SignUpRequest(name = "Jordan\u0000Ellis", email = newcomer), client())

        assertThat(answered).isEqualTo(newcomer)
        assertThat(users.findAllByEmailInAnyCase(newcomer)).isEmpty()
        assertThat(capture.awaitSentTo(newcomer, within = Duration.ofMillis(500))).isEmpty()
        assertThat(output.out.lines().single { "refused by the database" in it }).contains("ERROR")
    }

    @Test
    fun `a fourth sign-up of one address within the hour is turned away`() {
        repeat(3) { signUp(newcomer) }

        assertThatThrownBy { signUp(newcomer) }.isInstanceOf(TooManyRequestsException::class.java)
        assertThat(users.findAllByEmailInAnyCase(newcomer)).hasSize(1)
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
