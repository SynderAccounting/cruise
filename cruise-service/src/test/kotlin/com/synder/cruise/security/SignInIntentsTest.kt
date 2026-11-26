package com.synder.cruise.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpSession

/** The `?link=` code of Link in My Profile, kept in the browser's session for its own service's sign-in only (ACME-1458). */
class SignInIntentsTest {
    private val intents = SignInIntents()

    private fun authorization(
        session: MockHttpSession,
        registrationId: String,
        link: String? = null,
    ) {
        val request = MockHttpServletRequest().apply { setSession(session) }
        link?.let { request.setParameter(SignInIntents.LINK_PARAMETER, it) }
        intents.keepLinkCode(request, registrationId)
    }

    private fun callback(
        session: MockHttpSession,
        registrationId: String,
    ): String? = intents.takeLinkCode(MockHttpServletRequest().apply { setSession(session) }, registrationId)

    @Test
    fun `a code is taken once, by its own service's sign-in`() {
        val session = MockHttpSession()
        authorization(session, "github", link = "code-1")

        assertThat(callback(session, "github")).isEqualTo("code-1")
        assertThat(callback(session, "github")).isNull()
    }

    @Test
    fun `an abandoned Link does not turn the next sign-in in the browser into a link`() {
        val session = MockHttpSession()
        authorization(session, "github", link = "code-1")
        authorization(session, "github")

        assertThat(callback(session, "github")).isNull()
    }

    @Test
    fun `a code kept for one service is no code for another`() {
        val session = MockHttpSession()
        authorization(session, "github", link = "code-1")

        assertThat(callback(session, "atlassian")).isNull()
        assertThat(callback(session, "github")).describedAs("taken out by the other service's callback").isNull()
    }
}
