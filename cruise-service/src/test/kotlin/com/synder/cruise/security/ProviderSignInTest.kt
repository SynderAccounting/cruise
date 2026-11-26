package com.synder.cruise.security

import com.synder.cruise.email.EmailConfig
import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessage
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.email.EmailSettings
import com.synder.cruise.email.SmtpSecurity
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.SignInAccounts
import com.synder.cruise.security.service.UserIdentitiesService
import com.synder.cruise.security.service.UserIdentitiesService.Linked
import com.synder.cruise.tenancy.AddressProof
import com.synder.cruise.tenancy.CompanyDomains
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.Executor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.test.util.ReflectionTestUtils

/**
 * What a GitHub or Atlassian sign-in comes to: a linked service account signs in to its
 * account; GitHub's verified primary address links or makes an account as Google's does; Atlassian's address waits for a
 * mailed link opened in the same browser — and says the same to every address; Link in My Profile binds the service account
 * to the signed-in person's own account.
 */
class ProviderSignInTest {
    private val userIdentitiesService: UserIdentitiesService = mock(UserIdentitiesService::class.java)
    private val accounts: SignInAccounts = mock(SignInAccounts::class.java)
    private val users: UserRepository = mock(UserRepository::class.java)
    private val emailSettings: EmailSettings = mock(EmailSettings::class.java)

    /** What was "sent": a real delivery on this thread, into this list. */
    private val sent = mutableListOf<EmailMessage>()
    private val mail =
        EmailDelivery(emailSettings, { message, _ ->
            sent += message
            "250"
        }, Executor { it.run() }, false) {}
    private var now = Instant.parse("2026-11-04T10:00:00Z")
    private val intents = SignInIntents { now }
    private val domains = AllowedEmailDomains(domains = "acme.example")
    private val companyDomains: CompanyDomains = mock(CompanyDomains::class.java)

    private val signIns =
        ProviderSignIn(
            userIdentitiesService,
            accounts,
            users,
            domains,
            emailSettings,
            intents,
            mail,
            EmailMessages("https://portal.example"),
            SignUpLimits { now },
            companyDomains,
        )

    private val github = ProviderProfile(SignInProvider.GITHUB, "42", "ada", "ada@acme.example", true, "Ada", "Lovelace")
    private val unverifiedGithub = github.copy(email = null, emailVouched = false)
    private val atlassian = ProviderProfile(SignInProvider.ATLASSIAN, "557058:abc", "ada@acme.example", "ada@acme.example", false, "Ada", "Lovelace")

    private fun account(
        email: String = "ada@acme.example",
        enabled: Boolean = true,
    ): User =
        User(email = email, enabled = enabled, emailVerifiedAt = Instant.now()).also { ReflectionTestUtils.setField(it, "id", UUID.randomUUID()) }

    private fun linked(
        user: User,
        provider: SignInProvider = SignInProvider.GITHUB,
    ): UserIdentity {
        val identity = UserIdentity(userId = user.id!!, provider = provider, subject = "42", name = "ada")
        `when`(userIdentitiesService.find(provider, if (provider == SignInProvider.GITHUB) "42" else "557058:abc")).thenReturn(identity)
        `when`(users.findById(user.id!!)).thenReturn(Optional.of(user))
        return identity
    }

    @BeforeEach
    fun sending() {
        `when`(emailSettings.current()).thenReturn(
            EmailConfig(
                enabled = true,
                host = "smtp.example.com",
                port = 587,
                security = SmtpSecurity.STARTTLS,
                fromAddress = "hello@example.com",
                fromName = "Cruise",
                replyTo = null,
            ),
        )
    }

    /** The one message sent so far. */
    private fun sentMail(): EmailMessage = sent.single()

    @Test
    fun `a linked GitHub account signs in to its account and records the use`() {
        val ada = account()
        val identity = linked(ada)

        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.SignedIn(ada))
        verify(userIdentitiesService).used(identity, "ada")
    }

    @Test
    fun `a linked account still answers to its state and to the allowed domains`() {
        linked(account(enabled = false))
        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.DISABLED))

        linked(account(email = "ada@elsewhere.example"))
        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.DOMAIN_NOT_ALLOWED))
    }

    @Test
    fun `GitHub without a verified primary address is refused before anything is looked up`() {
        assertThat(signIns.signIn(unverifiedGithub, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.GITHUB_UNVERIFIED))
        verifyNoInteractions(accounts)
    }

    @Test
    fun `GitHub's verified address links the account of the address and tells its owner`() {
        val ada = account()
        `when`(accounts.existing("ada@acme.example")).thenReturn(ada)
        `when`(userIdentitiesService.link(ada.id!!, SignInProvider.GITHUB, "42", "ada")).thenReturn(Linked.NEW)

        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.SignedIn(ada))
        verify(accounts).confirmAddress(ada, "GitHub")
        val notice = sentMail()
        assertThat(notice.to).isEqualTo("ada@acme.example")
        assertThat(notice.subject).isEqualTo("GitHub was added to your Cruise sign-in")
        assertThat(notice.text).contains("GitHub account ada can now sign in")
    }

    @Test
    fun `GitHub's verified address of nobody makes an account as the sign-up mode allows, and none while it is closed`() {
        val made = account()
        `when`(accounts.create("ada@acme.example", "Ada", "Lovelace", AuthProvider.GITHUB, AddressProof.GitHub)).thenReturn(made)
        `when`(userIdentitiesService.link(made.id!!, SignInProvider.GITHUB, "42", "ada")).thenReturn(Linked.NEW)
        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.SignedIn(made))
        assertThat(sent).isEmpty()

        `when`(accounts.create("ada@acme.example", "Ada", "Lovelace", AuthProvider.GITHUB, AddressProof.GitHub)).thenReturn(null)
        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.SIGNUP_CLOSED))
    }

    @Test
    fun `a GitHub account another Cruise account took meanwhile fails the sign-in`() {
        val ada = account()
        `when`(accounts.existing("ada@acme.example")).thenReturn(ada)
        `when`(userIdentitiesService.link(ada.id!!, SignInProvider.GITHUB, "42", "ada")).thenReturn(Linked.TAKEN)

        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.SIGN_IN_FAILED))
    }

    @Test
    fun `Atlassian's address waits for a mailed link, whether or not it has an account`() {
        `when`(emailSettings.deliveryOn()).thenReturn(true)

        val outcome = signIns.signIn(atlassian, "10.0.0.1")

        assertThat(outcome).isInstanceOf(ProviderSignIn.Outcome.CheckEmail::class.java)
        assertThat((outcome as ProviderSignIn.Outcome.CheckEmail).maskedEmail).isEqualTo("a•••@acme.example")
        verifyNoInteractions(accounts)
        val link = sentMail()
        assertThat(link.to).isEqualTo("ada@acme.example")
        assertThat(link.link).startsWith("https://portal.example/sign-in/confirm#token=")
        assertThat(link.text).contains("valid for 30 minutes")
    }

    @Test
    fun `Atlassian's sign-in cannot wait for a link while the portal sends no email`() {
        `when`(emailSettings.deliveryOn()).thenReturn(false)

        assertThat(signIns.signIn(atlassian, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.CANNOT_CONFIRM_EMAIL))
        assertThat(sent).isEmpty()
    }

    /** Atlassian's sign-in of [profile] waiting for its link; answers the link's token and the browser's nonce. */
    private fun mailedLink(profile: ProviderProfile = atlassian): Pair<String, String> {
        `when`(emailSettings.deliveryOn()).thenReturn(true)
        val nonce = (signIns.signIn(profile, "10.0.0.1") as ProviderSignIn.Outcome.CheckEmail).nonce
        val token = sentMail().link!!.substringAfter("#token=")
        sent.clear()
        return token to nonce
    }

    @Test
    fun `the mailed link opened in the same browser links the account of the address and confirms it`() {
        val (token, nonce) = mailedLink()
        val ada = account()
        `when`(accounts.existing("ada@acme.example")).thenReturn(ada)
        `when`(userIdentitiesService.link(ada.id!!, SignInProvider.ATLASSIAN, "557058:abc", "ada@acme.example")).thenReturn(Linked.NEW)

        assertThat(signIns.confirm(token, nonce)).isEqualTo(ada)
        verify(accounts).confirmAddress(ada, "Atlassian")
        assertThat(sentMail().subject).isEqualTo("Atlassian was added to your Cruise sign-in")
    }

    @Test
    fun `the mailed link opens nothing in another browser, nor a second time, nor after thirty minutes`() {
        val (token, nonce) = mailedLink()
        assertThatThrownBy { signIns.confirm(token, "another browser's nonce") }.isInstanceOf(AccountRefusal::class.java)
        assertThatThrownBy { signIns.confirm(token, nonce) }.describedAs("spent by the wrong try").isInstanceOf(AccountRefusal::class.java)

        val (late, lateNonce) = mailedLink()
        now = now.plusSeconds(31 * 60)
        assertThatThrownBy { signIns.confirm(late, lateNonce) }.isInstanceOf(AccountRefusal::class.java)
        assertThatThrownBy { signIns.confirm(late, null) }.isInstanceOf(AccountRefusal::class.java)
    }

    @Test
    fun `the mailed link of a new address makes an account as the sign-up mode allows`() {
        val (token, nonce) = mailedLink()
        `when`(accounts.create("ada@acme.example", "Ada", "Lovelace", AuthProvider.ATLASSIAN, AddressProof.MailedLink)).thenReturn(null)

        assertThatThrownBy { signIns.confirm(token, nonce) }
            .isInstanceOfSatisfying(AccountRefusal::class.java) { assertThat(it.code).isEqualTo(AccountRefusal.SIGNUP_CLOSED) }
    }

    @Test
    fun `the mailed link of a disabled account signs nobody in`() {
        val (token, nonce) = mailedLink()
        `when`(accounts.existing("ada@acme.example")).thenReturn(account(enabled = false))

        assertThatThrownBy { signIns.confirm(token, nonce) }
            .isInstanceOfSatisfying(AccountRefusal::class.java) { assertThat(it.code).isEqualTo(ProviderSignIn.ACCOUNT_DISABLED) }
    }

    @Test
    fun `Link in My Profile binds the service account to the person's own account, whatever its address`() {
        val ada = account()
        `when`(users.findById(ada.id!!)).thenReturn(Optional.of(ada))
        `when`(users.findCredentialsVersionById(ada.id!!)).thenReturn(7)
        val other = github.copy(email = "ada.personal@gmail.com")
        `when`(userIdentitiesService.link(ada.id!!, SignInProvider.GITHUB, "42", "ada")).thenReturn(Linked.NEW)

        assertThat(signIns.link(LinkIntent(ada.id!!, SignInProvider.GITHUB, 7), other)).isNull()
        assertThat(sentMail().to).isEqualTo("ada@acme.example")
    }

    @Test
    fun `Link in My Profile fails for a service account taken, another service, or an account changed meanwhile`() {
        val ada = account()
        `when`(users.findById(ada.id!!)).thenReturn(Optional.of(ada))
        `when`(users.findCredentialsVersionById(ada.id!!)).thenReturn(7)
        `when`(userIdentitiesService.link(ada.id!!, SignInProvider.GITHUB, "42", "ada")).thenReturn(Linked.TAKEN)

        assertThat(signIns.link(LinkIntent(ada.id!!, SignInProvider.GITHUB, 7), github)).isEqualTo(ProviderSignIn.IDENTITY_TAKEN)
        assertThat(signIns.link(LinkIntent(ada.id!!, SignInProvider.ATLASSIAN, 7), github)).isEqualTo(ProviderSignIn.LINK_EXPIRED)
        assertThat(signIns.link(LinkIntent(ada.id!!, SignInProvider.GITHUB, 6), github)).isEqualTo(ProviderSignIn.LINK_EXPIRED)
    }

    @Test
    fun `a company domain's address is its Google Workspace's - neither GitHub nor Atlassian signs into it by its address`() {
        `when`(companyDomains.isCompanyAddress("ada@acme.example")).thenReturn(true)
        `when`(emailSettings.deliveryOn()).thenReturn(true)

        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.USE_GOOGLE))
        assertThat(signIns.signIn(atlassian, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.Refused(ProviderSignIn.USE_GOOGLE))
        verifyNoInteractions(accounts)
        assertThat(sent).isEmpty()
    }

    @Test
    fun `a company domain's account linked from My Profile signs in by the service account's id`() {
        `when`(companyDomains.isCompanyAddress("ada@acme.example")).thenReturn(true)
        val ada = account()
        linked(ada)

        assertThat(signIns.signIn(github, "10.0.0.1")).isEqualTo(ProviderSignIn.Outcome.SignedIn(ada))
    }

    @Test
    fun `a mailed link of a company domain's address opens nothing`() {
        val (token, nonce) = mailedLink()
        `when`(companyDomains.isCompanyAddress("ada@acme.example")).thenReturn(true)

        assertThatThrownBy { signIns.confirm(token, nonce) }
            .isInstanceOfSatisfying(AccountRefusal::class.java) { assertThat(it.code).isEqualTo(AccountRefusal.USE_GOOGLE) }
    }

    @Test
    fun `an account whose address is not confirmed links nothing`() {
        val unconfirmed = User(email = "ada@acme.example", emailVerifiedAt = null).also { ReflectionTestUtils.setField(it, "id", UUID.randomUUID()) }
        `when`(users.findById(unconfirmed.id!!)).thenReturn(Optional.of(unconfirmed))
        `when`(users.findCredentialsVersionById(unconfirmed.id!!)).thenReturn(7)

        assertThat(signIns.link(LinkIntent(unconfirmed.id!!, SignInProvider.GITHUB, 7), github)).isEqualTo(ProviderSignIn.ADDRESS_UNCONFIRMED)
        verifyNoInteractions(userIdentitiesService)
    }

    @Test
    fun `an address is masked to its first letter and its domain`() {
        assertThat(ProviderSignIn.masked("ada@acme.example")).isEqualTo("a•••@acme.example")
        assertThat(ProviderSignIn.masked("no-at-sign")).isEqualTo("your address")
    }
}
