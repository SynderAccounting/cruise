package com.synder.cruise.tenancy

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.OAuth2AuthenticationSuccessHandler
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.test.context.ActiveProfiles

/**
 * The company domains: an address of one — `acme.example` in the tests' database — is its Google Workspace's.
 * While sign-up is CLOSED (as seeded), a Google sign-in of one from a Workspace of a listed domain (`hd`) still makes an
 * account, in no organization: its people come into their company's organization by invitation, as anyone does. Any other
 * address, or another Workspace, is refused then — and a Google account no Workspace manages is not signed in at all. The list
 * fails shut: unset, emptied or unreadable, no address is a company's.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class CompanyDomainsIntegrationTest {
    @Autowired lateinit var companyDomains: CompanyDomains

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var google: OAuth2AuthenticationSuccessHandler

    @Autowired lateinit var passwords: PasswordEncoder

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** A Google sign-in from the company's Workspace. */
    private val workspace = AddressProof.Google(hostedDomain = "acme.example")

    private val email = "company-newcomer@acme.example"
    private val outsider = "company-newcomer@gmail.example"
    private val colleague = "company-colleague@acme.example"

    @AfterEach
    fun tearDown() {
        listOf(email, outsider, colleague).forEach { users.findAllByEmailInAnyCase(it).forEach(users::delete) }
    }

    /**
     * Google signs [address] in, verified, from the Google Workspace of [hostedDomain] (none: a consumer account) — through
     * the portal's own handler, as a browser's sign-in reaches it — and the browser is sent where [expected] says.
     */
    private fun googleSignIn(
        address: String,
        hostedDomain: String? = "acme.example",
        expected: String = "/oauth2/callback?code=",
    ) {
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-$address")
                .claim("email", address)
                .claim("email_verified", true)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .claims { claims -> hostedDomain?.let { claims["hd"] = it } }
                .build()
        val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
        val response = MockHttpServletResponse()
        google.onAuthenticationSuccess(
            MockHttpServletRequest(),
            response,
            OAuth2AuthenticationToken(DefaultOidcUser(authorities, idToken), authorities, "google"),
        )
        assertThat(response.redirectedUrl).describedAs(address).contains(expected)
    }

    /** The end of the road for a new acme.example hire: the company's Workspace, the list as the tests' database has it, the portal's handler. */
    @Test
    fun `while sign-up is CLOSED, a company address from its Workspace makes an account, in no organization`() {
        googleSignIn(email)

        val user = users.findByEmail(email)!!
        assertThat(user.authProvider).isEqualTo(AuthProvider.GOOGLE)
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull(),
        ).describedAs("a company's people come in by invitation").isNull()
    }

    /**
     * Google's sign-in admits acme.example only here (ALLOWED_EMAIL_DOMAINS), so a domain off the list is acme.example with the
     * list naming another domain. A consumer Google account made with an acme.example address — a former employee's, say — has
     * no Workspace (`hd`), however verified Google says its address is: Google does not vouch for it, and it is refused
     * before any account is looked up or made.
     */
    @Test
    fun `while sign-up is CLOSED, a domain off the list gets no account, and an address from no Workspace none at all`() {
        googleSignIn(email, hostedDomain = null, expected = "/login?error=google_not_authoritative")
        val seeded = platformValue()
        try {
            setPlatformValue("""["partner.io"]""")
            googleSignIn(colleague, expected = "/login?error=signup_closed")
        } finally {
            setPlatformValue(seeded)
        }

        assertThat(users.findAllByEmailInAnyCase(email)).isEmpty()
        assertThat(users.findAllByEmailInAnyCase(colleague)).isEmpty()
    }

    /** The list fails shut: with no row of it at all, no address is a company's. */
    @Test
    fun `with the list's row gone, a company address from its Workspace gets no account while sign-up is CLOSED`() {
        withoutPlatformRow {
            assertThat(companyDomains.isCompanyAddress(email)).isFalse()
            googleSignIn(email, expected = "/login?error=signup_closed")
        }

        assertThat(users.findAllByEmailInAnyCase(email)).isEmpty()
    }

    /** It fails shut too on a value no save lets through, written straight to the database, and the log says why. */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `with the list unreadable, no address is a company's, and the log says so`(output: CapturedOutput) {
        val seeded = platformValue()
        try {
            setPlatformValue("acme.example")
            assertThat(companyDomains.isCompanyAddress(email)).isFalse()
            googleSignIn(email, expected = "/login?error=signup_closed")
        } finally {
            setPlatformValue(seeded)
        }

        assertThat(users.findAllByEmailInAnyCase(email)).isEmpty()
        assertThat(output.out).contains("${PlatformSettingKeys.COMPANY_DOMAINS} is not a JSON array of domains: no address is a company's")
    }

    /** Nothing takes a company account's password away at a Google sign-in: its person comes in by invitation, as they are. */
    @Test
    fun `a Google sign-in leaves the password of a company address's account as it is, and joins it to nothing`() {
        val user =
            users.save(
                User(
                    email = email,
                    password = passwords.encode("my own password"),
                    authProvider = AuthProvider.LOCAL,
                    emailVerifiedAt = Instant.now(),
                ),
            )
        val version = users.findByEmail(email)!!.credentialsVersion

        googleSignIn(email)

        val after = users.findByEmail(email)!!
        assertThat(passwords.matches("my own password", after.password)).isTrue()
        assertThat(after.credentialsVersion).isEqualTo(version)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(user.id!!).singleOrNull()).isNull()
    }

    @Test
    fun `a company domain, and a Workspace's primary domain, are matched in any case`() {
        assertThat(companyDomains.isCompanyAddress("Company-Newcomer@ACME.example")).isTrue()
        assertThat(companyDomains.admits(colleague, AddressProof.Google(hostedDomain = "ACME.example"))).isTrue()
    }

    @Test
    fun `an address of another domain, or one from no Workspace or another Workspace, is not admitted`() {
        assertThat(companyDomains.isCompanyAddress(outsider)).isFalse()
        assertThat(companyDomains.admits(outsider, workspace)).isFalse()
        assertThat(companyDomains.admits(email, AddressProof.Google(hostedDomain = null))).isFalse()
        assertThat(companyDomains.admits(email, AddressProof.Google(hostedDomain = "acme-holdings.example"))).isFalse()
        assertThat(companyDomains.admits(email, workspace)).isTrue()
    }

    @Test
    fun `with the list emptied, no address is a company's`() {
        val seeded = platformValue()
        try {
            setPlatformValue("[]")

            assertThat(companyDomains.isCompanyAddress(email)).isFalse()
            assertThat(companyDomains.admits(email, workspace)).isFalse()
        } finally {
            setPlatformValue(seeded)
        }
    }

    private fun platformValue(): String =
        jdbc.queryForObject(
            "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
            String::class.java,
            PlatformSettingKeys.COMPANY_DOMAINS,
        )!!

    /** The company domains' platform row set as an administrator's save would leave it, the cached value forgotten. */
    private fun setPlatformValue(value: String) {
        jdbc.update(
            "UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
            value,
            PlatformSettingKeys.COMPANY_DOMAINS,
        )
        settings.evict()
    }

    /** [block] with the platform row deleted, the cached value forgotten; the row is put back afterwards as it was, every column of it. */
    private fun withoutPlatformRow(block: () -> Unit) {
        val platformRow = "key = ? AND org_id IS NULL AND project_id IS NULL"
        val row = jdbc.queryForMap("SELECT * FROM settings WHERE $platformRow", PlatformSettingKeys.COMPANY_DOMAINS).filterValues { it != null }
        jdbc.update("DELETE FROM settings WHERE $platformRow", PlatformSettingKeys.COMPANY_DOMAINS)
        settings.evict()
        try {
            block()
        } finally {
            jdbc.update(
                "INSERT INTO settings (${row.keys.joinToString()}) VALUES (${row.keys.joinToString { "?" }})",
                *row.values.toTypedArray(),
            )
            settings.evict()
        }
    }
}
