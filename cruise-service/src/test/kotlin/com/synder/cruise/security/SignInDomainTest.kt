package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.dto.RefreshTokenRequest
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AuthService
import com.synder.cruise.security.service.LastSeen
import com.synder.cruise.security.service.OpenInvitations
import com.synder.cruise.security.service.OrganizationCreationRule
import com.synder.cruise.security.service.SignInAccounts
import com.synder.cruise.security.service.UserIdentitiesService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.CompanyDomains
import com.synder.cruise.tenancy.service.TenantAccessService
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser

/**
 * Both ways of signing in answer to the same list of domains (ALLOWED_EMAIL_DOMAINS). Google's sign-in also refuses an address Google has not verified or does not vouch for, and makes a new account only as the sign-up mode allows.
 */
class SignInDomainTest {
    private val userRepository: UserRepository = mock(UserRepository::class.java)
    private val roleRepository: RoleRepository = mock(RoleRepository::class.java)
    private val tokens: JwtTokenProvider = mock(JwtTokenProvider::class.java)
    private val authenticationManager: AuthenticationManager = mock(AuthenticationManager::class.java)
    private val companyDomains: CompanyDomains = mock(CompanyDomains::class.java)
    private val signUpSettings: SignUpSettings = mock(SignUpSettings::class.java)
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val partnerOnly = AllowedEmailDomains(domains = "partner.io")
    private val anyDomain = AllowedEmailDomains(domains = "*")

    init {
        `when`(signUpSettings.mode()).thenReturn(SignupMode.INVITE_ONLY)
        `when`(settings.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")).thenReturn("""["gmail.com", "googlemail.com"]""")
    }

    /** An account of [email] whose address is confirmed, as a Google sign-in leaves it. */
    private fun confirmed(
        email: String,
        enabled: Boolean = true,
    ) = User(email = email, enabled = enabled, emailVerifiedAt = Instant.now())

    /**
     * Signs [email] in with Google — as [known], the portal's account of theirs; as a person new to it when null — with an
     * address Google says is [verified] (null: it says nothing), from the Workspace of [hostedDomain], into a portal that lets
     * in [domains].
     */
    private fun googleSignIn(
        email: String,
        known: User? = confirmed(email),
        verified: Boolean? = true,
        hostedDomain: String? = "partner.io",
        domains: AllowedEmailDomains = partnerOnly,
    ): String? {
        `when`(userRepository.findByEmail(email)).thenReturn(known)
        `when`(tokens.generateAccessToken(email)).thenReturn("access")
        `when`(tokens.generateRefreshToken(email)).thenReturn("refresh")
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-$email")
                .claim("email", email)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .claims { claims ->
                    verified?.let { claims["email_verified"] = it }
                    hostedDomain?.let { claims["hd"] = it }
                }.build()
        val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
        val authentication = mock(Authentication::class.java)
        `when`(authentication.principal).thenReturn(DefaultOidcUser(authorities, idToken))
        val response = MockHttpServletResponse()
        OAuth2AuthenticationSuccessHandler(
            userRepository,
            tokens,
            "https://portal.example",
            domains,
            PendingAuthCodes(),
            SecurityContexts(),
            GoogleAuthority(settings),
            SignInAccounts(
                userRepository,
                roleRepository,
                signUpSettings,
                companyDomains,
                mock(OpenInvitations::class.java),
                mock(ApplicationEventPublisher::class.java),
                mock(UserIdentitiesService::class.java),
            ),
            mock(UserIdentitiesService::class.java),
            mock(ProviderSignIn::class.java),
            SignInIntents(),
            mock(LastSeen::class.java),
            unrecordedSessions(tokens),
        ).onAuthenticationSuccess(MockHttpServletRequest(), response, authentication)
        return response.redirectedUrl
    }

    @Test
    fun `Google sign-in lets in an account of a configured domain`() {
        assertThat(googleSignIn("anna@partner.io")).startsWith("https://portal.example/oauth2/callback?code=")
    }

    @Test
    fun `Google sign-in turns away an account outside the configured domains`() {
        assertThat(googleSignIn("kate@acme.example")).isEqualTo("https://portal.example/login?error=domain_not_allowed")
        verifyNoInteractions(companyDomains)
    }

    /** An unverified claim must neither sign into an account nor take one over — nothing is even looked up. */
    @Test
    fun `an address Google does not say is verified is refused before anything is looked up`() {
        assertThat(googleSignIn("anna@partner.io", verified = null)).isEqualTo("https://portal.example/login?error=unverified")
        assertThat(googleSignIn("anna@partner.io", verified = false)).isEqualTo("https://portal.example/login?error=unverified")

        verify(userRepository, never()).findByEmail(ArgumentMatchers.anyString())
        verifyNoInteractions(companyDomains)
    }

    /** The account is in no organization: a person comes into one by invitation, or makes their own. */
    @Test
    fun `a first Google sign-in creates the account, its address confirmed`() {
        `when`(roleRepository.findByName(Roles.USER)).thenReturn(Role(name = Roles.USER))
        val saved = mutableListOf<User>()
        `when`(userRepository.save(ArgumentMatchers.any(User::class.java))).thenAnswer { (it.arguments[0] as User).also(saved::add) }

        assertThat(googleSignIn("newcomer@partner.io", known = null)).startsWith("https://portal.example/oauth2/callback?code=")

        assertThat(saved.single().email).isEqualTo("newcomer@partner.io")
        assertThat(saved.single().emailVerifiedAt).isNotNull()
        verifyNoInteractions(companyDomains)
    }

    @Test
    fun `while sign-up is CLOSED, a new address of no company domain gets no account`() {
        `when`(signUpSettings.mode()).thenReturn(SignupMode.CLOSED)

        assertThat(googleSignIn("newcomer@partner.io", known = null)).isEqualTo("https://portal.example/login?error=signup_closed")

        verify(userRepository, never()).save(ArgumentMatchers.any(User::class.java))
    }

    @Test
    fun `a known person's Google sign-in makes no account and asks nothing of the company domains`() {
        val kate = confirmed("kate@gmail.com")

        assertThat(googleSignIn("kate@gmail.com", known = kate, hostedDomain = null, domains = anyDomain))
            .startsWith("https://portal.example/oauth2/callback?code=")

        verify(userRepository, never()).save(ArgumentMatchers.any(User::class.java))
        verifyNoInteractions(companyDomains)
    }

    /**
     * Of an address Google does not host, `email_verified` says only that it was verified once. From
     * no Workspace and of no consumer domain, it is refused before any account is looked up — one exists or not.
     */
    @Test
    fun `a verified address Google does not host, from no Workspace, is refused before anything is looked up`() {
        for (known in listOf(confirmed("anna@partner.io"), null)) {
            assertThat(googleSignIn("anna@partner.io", known = known, hostedDomain = null))
                .isEqualTo("https://portal.example/login?error=google_not_authoritative")
        }

        verify(userRepository, never()).findByEmail(ArgumentMatchers.anyString())
        verifyNoInteractions(companyDomains)
    }

    @Test
    fun `a verified Gmail address needs no Workspace, and a Workspace account no consumer domain`() {
        assertThat(
            googleSignIn("kate@gmail.com", hostedDomain = null, domains = anyDomain),
        ).startsWith("https://portal.example/oauth2/callback?code=")
        assertThat(googleSignIn("anna@partner.io", hostedDomain = "partner.io")).startsWith("https://portal.example/oauth2/callback?code=")
    }

    @Test
    fun `a disabled person is turned away`() {
        assertThat(googleSignIn("off@partner.io", known = confirmed("off@partner.io", enabled = false)))
            .isEqualTo("https://portal.example/login?error=disabled")
        verifyNoInteractions(companyDomains)
    }

    /**
     * The emergency brake: with ALLOWED_EMAIL_DOMAINS set back, a session of an address it no
     * longer lets in renews nothing — refused as a refresh of a disabled account is.
     */
    @Test
    fun `a refresh answers to the same list and names it`() {
        val jwt = JwtTokenProvider("sign-in-domain-test-secret-long-enough-for-hs256", 900_000, 604_800_000)
        val auth =
            AuthService(
                userRepository,
                jwt,
                authenticationManager,
                partnerOnly,
                mock(TenantAccessService::class.java),
                signUpSettings,
                mock(OpenInvitations::class.java),
                mock(OrganizationCreationRule::class.java),
                mock(LastSeen::class.java),
                unrecordedSessions(jwt),
            )
        `when`(userRepository.findByEmail("kate@acme.example")).thenReturn(confirmed("kate@acme.example"))
        `when`(userRepository.findByEmail("anna@partner.io")).thenReturn(confirmed("anna@partner.io"))

        assertThatThrownBy { auth.refresh(RefreshTokenRequest(jwt.generateRefreshToken("kate@acme.example"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Only @partner.io accounts are allowed")
        val renewed = auth.refresh(RefreshTokenRequest(jwt.generateRefreshToken("anna@partner.io")))
        assertThat(jwt.getEmailFromToken(renewed.accessToken)).isEqualTo("anna@partner.io")
    }

    @Test
    fun `password sign-in answers to the same list and names it`() {
        val auth =
            AuthService(
                userRepository,
                tokens,
                authenticationManager,
                partnerOnly,
                mock(TenantAccessService::class.java),
                signUpSettings,
                mock(OpenInvitations::class.java),
                mock(OrganizationCreationRule::class.java),
                mock(LastSeen::class.java),
                unrecordedSessions(tokens),
            )

        assertThatThrownBy { auth.login(LoginRequest(email = "kate@acme.example", password = "x")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Only @partner.io accounts are allowed")
        verify(authenticationManager, never()).authenticate(ArgumentMatchers.any())
    }
}
