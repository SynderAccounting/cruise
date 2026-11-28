package com.synder.cruise.security

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class GitHubAppCallbackFilterTest {
    private val filter = GitHubAppCallbackFilter("https://cruise.example.com")
    private val chain = mock(FilterChain::class.java)

    private fun callback(vararg parameters: Pair<String, String>) =
        MockHttpServletRequest("GET", "/login/oauth2/code/github").apply { parameters.forEach { (name, value) -> addParameter(name, value) } }

    @Test
    fun `a connection's return goes on to the GitHub section with its state and code`() {
        val request = callback("state" to "github-app.abc", "code" to "c/1+2")
        val response = MockHttpServletResponse()

        filter.doFilter(request, response, chain)

        assertThat(response.redirectedUrl)
            .isEqualTo("https://cruise.example.com/org/settings?tab=c-github&github-app-state=github-app.abc&github-app-code=c%2F1%2B2")
        verify(chain, never()).doFilter(request, response)
    }

    /** The settings page lives under the organization's address. */
    @Test
    fun `a connection's return goes to the settings of the organization that started it, an unknown one to the old address`() {
        val started = GitHubAppCallbackFilter("https://cruise.example.com") { state -> "acme".takeIf { state == "github-app.abc" } }
        val known = MockHttpServletResponse()
        val unknown = MockHttpServletResponse()

        started.doFilter(callback("state" to "github-app.abc", "code" to "c1"), known, chain)
        started.doFilter(callback("state" to "github-app.old", "code" to "c1"), unknown, chain)

        assertThat(known.redirectedUrl)
            .isEqualTo("https://cruise.example.com/o/acme/settings?tab=c-github&github-app-state=github-app.abc&github-app-code=c1")
        assertThat(unknown.redirectedUrl)
            .isEqualTo("https://cruise.example.com/org/settings?tab=c-github&github-app-state=github-app.old&github-app-code=c1")
    }

    @Test
    fun `a refused authorization goes on with GitHub's error`() {
        val response = MockHttpServletResponse()

        filter.doFilter(callback("state" to "github-app.abc", "error" to "access_denied"), response, chain)

        assertThat(response.redirectedUrl)
            .isEqualTo("https://cruise.example.com/org/settings?tab=c-github&github-app-state=github-app.abc&github-app-error=access_denied")
    }

    @Test
    fun `a sign-in's return, or Atlassian's, passes on`() {
        val signIn = callback("state" to "c2lnbi1pbg", "code" to "c1")
        val atlassian = MockHttpServletRequest("GET", "/login/oauth2/code/atlassian").apply { addParameter("state", "github-app.abc") }
        val response = MockHttpServletResponse()

        filter.doFilter(signIn, response, chain)
        filter.doFilter(atlassian, response, chain)

        verify(chain).doFilter(signIn, response)
        verify(chain).doFilter(atlassian, response)
        assertThat(response.redirectedUrl).isNull()
    }
}
