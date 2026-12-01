package com.synder.cruise.security.service

import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.SignInIntents
import com.synder.cruise.security.SignInProviders
import com.synder.cruise.security.asDemoAccount
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserIdentity
import com.synder.cruise.security.repository.UserRepository
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.web.server.ResponseStatusException

/**
 * My Profile's Sign-in methods (ACME-1458): every service set up and any still linked, Google shown and never unlinked, and
 * never the last way into the account.
 */
class SignInMethodsServiceTest {
    private val users: UserRepository = mock(UserRepository::class.java)
    private val userIdentitiesService: UserIdentitiesService = mock(UserIdentitiesService::class.java)
    private val providers: SignInProviders = mock(SignInProviders::class.java)
    private val intents = SignInIntents()
    private val methods = SignInMethodsService(users, userIdentitiesService, providers, intents)

    init {
        `when`(providers.isAvailable(SignInProvider.GOOGLE)).thenReturn(true)
        `when`(providers.isAvailable(SignInProvider.GITHUB)).thenReturn(true)
    }

    private fun account(
        password: String? = null,
        provider: AuthProvider = AuthProvider.GITHUB,
        vararg linked: SignInProvider,
    ): User {
        val user = User(email = "ada@acme.example", password = password, authProvider = provider, emailVerifiedAt = Instant.now())
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID())
        `when`(users.findByEmail("ada@acme.example")).thenReturn(user)
        `when`(userIdentitiesService.of(user.id!!)).thenReturn(
            linked.map { UserIdentity(userId = user.id!!, provider = it, subject = "s-$it", name = "n-$it", lastUsedAt = Instant.EPOCH) },
        )
        return user
    }

    @Test
    fun `the list shows the services set up and any still linked, Google by the account's address`() {
        account(password = "hash", provider = AuthProvider.GOOGLE, SignInProvider.GITHUB, SignInProvider.ATLASSIAN)

        val shown = methods.of("ada@acme.example")

        assertThat(shown.hasPassword).isTrue()
        assertThat(shown.methods.map { it.provider }).containsExactly("GOOGLE", "GITHUB", "ATLASSIAN")
        val google = shown.methods.first()
        assertThat(google.linked).isTrue()
        assertThat(google.name).isEqualTo("ada@acme.example")
        assertThat(google.canUnlink).isFalse()
        assertThat(shown.methods[1].canUnlink).isTrue()
    }

    @Test
    fun `the only way in cannot be unlinked`() {
        val ada = account(password = null, provider = AuthProvider.GITHUB, SignInProvider.GITHUB)

        assertThat(
            methods
                .of("ada@acme.example")
                .methods
                .single { it.provider == "GITHUB" }
                .canUnlink,
        ).isFalse()
        assertThatThrownBy { methods.unlink("ada@acme.example", SignInProvider.GITHUB) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT) }
        verify(userIdentitiesService, never()).unlink(ada.id!!, SignInProvider.GITHUB)
    }

    @Test
    fun `a service is unlinked while another way in remains`() {
        val ada = account(password = null, provider = AuthProvider.GITHUB, SignInProvider.GITHUB, SignInProvider.ATLASSIAN)

        methods.unlink("ada@acme.example", SignInProvider.GITHUB)

        verify(userIdentitiesService).unlink(ada.id!!, SignInProvider.GITHUB)
    }

    @Test
    fun `Google is never unlinked, nor linked`() {
        account(password = "hash", provider = AuthProvider.GOOGLE)
        val request = MockHttpServletRequest()
        val response = MockHttpServletResponse()

        assertThatThrownBy { methods.unlink("ada@acme.example", SignInProvider.GOOGLE) }.isInstanceOf(ResponseStatusException::class.java)
        assertThatThrownBy {
            methods.startLink(
                "ada@acme.example",
                SignInProvider.GOOGLE,
                request,
                response,
            )
        }.isInstanceOf(ResponseStatusException::class.java)
    }

    @Test
    fun `starting Link answers the service's sign-in with a code, and sets the browser's nonce`() {
        account(password = "hash", provider = AuthProvider.GOOGLE)
        val response = MockHttpServletResponse()

        val path = methods.startLink("ada@acme.example", SignInProvider.GITHUB, MockHttpServletRequest(), response)

        assertThat(path).startsWith("/oauth2/authorization/github?link=")
        val cookie = response.getHeader("Set-Cookie")!!
        assertThat(cookie)
            .startsWith("cruise_sign_in_link=")
            .contains("HttpOnly")
            .contains("SameSite=Lax")
            .contains("Max-Age=300")
    }

    @Test
    fun `an account whose address is not confirmed cannot start Link`() {
        account(password = "a manager's hash", provider = AuthProvider.LOCAL)
        ReflectionTestUtils.setField(users.findByEmail("ada@acme.example")!!, "emailVerifiedAt", null)

        assertThatThrownBy { methods.startLink("ada@acme.example", SignInProvider.GITHUB, MockHttpServletRequest(), MockHttpServletResponse()) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT) }
    }

    @Test
    fun `a service not set up here cannot be linked`() {
        account(password = "hash", provider = AuthProvider.GOOGLE)

        assertThatThrownBy { methods.startLink("ada@acme.example", SignInProvider.ATLASSIAN, MockHttpServletRequest(), MockHttpServletResponse()) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND) }
    }

    /** The second line behind the request check: whatever path reaches the service, a demo account's ways to sign in stay. */
    @Test
    fun `a demo account links and unlinks no way to sign in`() {
        asDemoAccount("ada@acme.example") {
            assertThatThrownBy {
                methods.startLink("ada@acme.example", SignInProvider.GITHUB, MockHttpServletRequest(), MockHttpServletResponse())
            }.isInstanceOf(DemoAccountRefusal::class.java)
            assertThatThrownBy { methods.unlink("ada@acme.example", SignInProvider.GITHUB) }.isInstanceOf(DemoAccountRefusal::class.java)
        }
        verifyNoInteractions(users, userIdentitiesService)
    }
}
