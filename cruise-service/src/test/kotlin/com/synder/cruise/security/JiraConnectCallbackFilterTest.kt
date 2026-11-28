package com.synder.cruise.security

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class JiraConnectCallbackFilterTest {
    private val filter = JiraConnectCallbackFilter("https://cruise.example.com/")
    private val chain = mock(FilterChain::class.java)

    private fun callback(vararg parameters: Pair<String, String>) =
        MockHttpServletRequest("GET", "/login/oauth2/code/atlassian").apply { parameters.forEach { (name, value) -> addParameter(name, value) } }

    @Test
    fun `a connection's return goes on to the settings page with its state and code`() {
        val request = callback("state" to "jira-connect.abc", "code" to "c/1+2")
        val response = MockHttpServletResponse()

        filter.doFilter(request, response, chain)

        assertThat(response.redirectedUrl)
            .isEqualTo("https://cruise.example.com/org/settings?tab=connections&jira-state=jira-connect.abc&jira-code=c%2F1%2B2")
        verify(chain, never()).doFilter(request, response)
    }

    /** The settings page lives under the organization's address. */
    @Test
    fun `a connection's return goes to the settings of the organization that started it`() {
        val started = JiraConnectCallbackFilter("https://cruise.example.com/") { state -> "acme".takeIf { state == "jira-connect.abc" } }
        val response = MockHttpServletResponse()

        started.doFilter(callback("state" to "jira-connect.abc", "code" to "c1"), response, chain)

        assertThat(response.redirectedUrl)
            .isEqualTo("https://cruise.example.com/o/acme/settings?tab=connections&jira-state=jira-connect.abc&jira-code=c1")
    }

    @Test
    fun `an organization that cannot be read sends the return to the old address`() {
        val broken = JiraConnectCallbackFilter("https://cruise.example.com/") { error("the database is down") }
        val response = MockHttpServletResponse()

        broken.doFilter(callback("state" to "jira-connect.abc", "code" to "c1"), response, chain)

        assertThat(
            response.redirectedUrl,
        ).isEqualTo("https://cruise.example.com/org/settings?tab=connections&jira-state=jira-connect.abc&jira-code=c1")
    }

    @Test
    fun `a refused consent goes on with Atlassian's error`() {
        val response = MockHttpServletResponse()

        filter.doFilter(callback("state" to "jira-connect.abc", "error" to "access_denied"), response, chain)

        assertThat(response.redirectedUrl)
            .isEqualTo("https://cruise.example.com/org/settings?tab=connections&jira-state=jira-connect.abc&jira-error=access_denied")
    }

    @Test
    fun `a sign-in's return passes on to the sign-in`() {
        val request = callback("state" to "c2lnbi1pbg", "code" to "c1")
        val response = MockHttpServletResponse()

        filter.doFilter(request, response, chain)

        verify(chain).doFilter(request, response)
        assertThat(response.redirectedUrl).isNull()
    }
}
