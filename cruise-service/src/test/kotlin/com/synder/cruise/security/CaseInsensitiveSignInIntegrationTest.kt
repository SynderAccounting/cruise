package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AuthService
import java.time.Instant
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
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
 * An email's case is not its identity: a password sign-in typed in another case signs the account in and its
 * refresh works; a Google sign-in in another case is the existing account's, never a second one; a new Google account is
 * stored in lower case. Every token names the account as it is stored.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class CaseInsensitiveSignInIntegrationTest {
    @Autowired lateinit var authService: AuthService

    @Autowired lateinit var google: OAuth2AuthenticationSuccessHandler

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var passwords: PasswordEncoder

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val stored = "Case.Sign@acme.example"
    private val newcomer = "new.case@acme.example"

    /** `ſ` (U+017F, long s) upper-cases to `S`, but lower-cases to itself: to `lower()` this address is not [plainS]'s. */
    private val longS = "\u017Fam.case@acme.example"
    private val plainS = "sam.case@acme.example"

    @AfterEach
    fun cleanUp() {
        listOf(stored, newcomer, longS, plainS).forEach { email -> users.findAllByEmailInAnyCase(email).forEach(users::delete) }
    }

    private fun account(password: String? = null) =
        users.save(User(email = stored, password = password?.let(passwords::encode), authProvider = AuthProvider.LOCAL))

    @Test
    fun `a password sign-in typed in another case signs the account in, and both tokens name it as stored`() {
        account(password = "long-enough-password")

        val signedIn = authService.login(LoginRequest(email = "case.sign@ACME.EXAMPLE", password = "long-enough-password"))

        assertThat(tokens.getEmailFromToken(signedIn.accessToken)).isEqualTo(stored)
        assertThat(tokens.getEmailFromToken(signedIn.refreshToken)).isEqualTo(stored)
        val refreshed = authService.refresh(RefreshTokenRequest(refreshToken = signedIn.refreshToken))
        assertThat(tokens.getEmailFromToken(refreshed.accessToken)).isEqualTo(stored)
    }

    @Test
    fun `a Google sign-in in another case is the existing account's, and makes no second one`() {
        account()

        val signedIn = googleSignIn("CASE.SIGN@Acme.example")

        assertThat(users.findAllByEmailInAnyCase(stored).map { it.email }).containsExactly(stored)
        assertThat(tokens.getEmailFromToken(signedIn.accessToken)).isEqualTo(stored)
        assertThat(tokens.getEmailFromToken(signedIn.refreshToken)).isEqualTo(stored)
    }

    @Test
    fun `a new Google account is stored in lower case, and its tokens name it so`() {
        val signedIn = googleSignIn("New.Case@Acme.example")

        assertThat(users.findAllByEmailInAnyCase(newcomer).map { it.email }).containsExactly(newcomer)
        assertThat(tokens.getEmailFromToken(signedIn.accessToken)).isEqualTo(newcomer)
    }

    /**
     * An address in any case is looked up folded as `uq_users_email_lower` folds it, with `lower()`. Folded with `upper()`,
     * `SAM.CASE@` would find both accounts here, which the index lets live side by side: no single account, so a Google
     * sign-in would make a new one and meet the index (a 500), and a password sign-in would find nobody.
     */
    @Test
    fun `an address in another case is the account the index knows, beside one only upper case would confuse it with`() {
        assertThat(jdbc.queryForObject("SELECT upper(chr(383)) || lower(chr(383))", String::class.java))
            .describedAs("this database folds a long s up to S and down to itself, the asymmetry this test needs")
            .isEqualTo("S\u017F")
        users.save(User(email = longS, authProvider = AuthProvider.LOCAL))
        // Confirmed, so its password signs in.
        users.save(
            User(
                email = plainS,
                password = passwords.encode("long-enough-password"),
                authProvider = AuthProvider.LOCAL,
                emailVerifiedAt = Instant.now(),
            ),
        )

        assertThat(users.findAllByEmailInAnyCase("SAM.CASE@acme.example").map { it.email }).containsExactly(plainS)
        val password = authService.login(LoginRequest(email = "SAM.CASE@acme.example", password = "long-enough-password"))
        assertThat(tokens.getEmailFromToken(password.accessToken)).isEqualTo(plainS)
        val google = googleSignIn("SAM.CASE@acme.example")
        assertThat(tokens.getEmailFromToken(google.accessToken)).isEqualTo(plainS)
    }

    /** Google signs [email] in, verified, from the company's Workspace: what the portal hands the browser for its one-time code. */
    private fun googleSignIn(email: String): com.synder.cruise.security.dto.AuthResponse {
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-$email")
                .claim("email", email)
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
        return requireNotNull(google.exchange(response))
    }
}
