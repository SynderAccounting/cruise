package com.synder.cruise.delivery.external.controller

import com.synder.cruise.delivery.external.AgentBriefs
import com.synder.cruise.delivery.external.service.AgentApiService
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * The briefs as the API serves them: an agent reads its own with its token, people read any of them by its key. Spring MVC
 * itself answers the conditional request, so these run it: an agent that polls the brief before every cycle reads it only
 * when it changed.
 */
class AgentBriefEndpointsTest {
    private companion object {
        const val HTTPS = 443
    }

    private val agentApiService: AgentApiService = mock(AgentApiService::class.java)

    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(
                AgentApiController(agentApiService, AgentBriefs()),
                AgentRegistryController(mock(AgentRegistryService::class.java), AgentBriefs()),
            ).setControllerAdvice(ErrorHandlingControllerAdvice())
            .build()

    private fun call(request: MockHttpServletRequestBuilder): MockHttpServletResponse = mvc.perform(request).andReturn().response

    @Test
    fun `an agent reads the brief of the phases it serves, with this portal's address in it`() {
        `when`(agentApiService.servedPhases()).thenReturn(setOf("IMPLEMENT", "REVIEW"))

        val response = call(get("/api/agent/brief"))

        assertEquals(200, response.status)
        assertTrue(response.contentType!!.startsWith("text/markdown"), response.contentType)
        assertNotNull(response.getHeader("ETag"))
        val brief = response.getContentAsString(Charsets.UTF_8)
        assertTrue(brief.startsWith("# Cruise external agent — the IMPLEMENT brief"), brief.take(80))
        assertTrue(brief.contains("Base: `http://localhost/api/agent`"), "the address the request came in on")
    }

    /**
     * No brief holds a portal's address: where one names the API there is a placeholder, and each portal fills in the
     * address its reader came to it by. Two portals built from the same code each name themselves — to an agent reading
     * its brief, and to a person reading one under Settings → Agents.
     */
    @Test
    fun `a brief names the portal it is read from, whichever host that is`() {
        `when`(agentApiService.servedPhases()).thenReturn(setOf("PLAN", "IMPLEMENT", "TESTING"))

        for (host in listOf("cruise.acme.example", "app.cruise.example")) {
            val at = { request: MockHttpServletRequestBuilder ->
                call(
                    request.with {
                        it.scheme = "https"
                        it.serverName = host
                        it.serverPort = HTTPS
                        it
                    },
                ).getContentAsString(Charsets.UTF_8)
            }
            val readByItsAgent = at(get("/api/agent/brief"))
            val readByPeople = AgentBriefs.Brief.entries.joinToString("\n") { at(get("/api/delivery/agents/briefs/${it.key}")) }

            for (brief in listOf(readByItsAgent, readByPeople)) {
                assertTrue(brief.contains("GET https://$host/api/agent/brief"), host)
                assertTrue(brief.contains("Base: `https://$host/api/agent"), host)
                assertTrue(!brief.contains(AgentBriefs.PLACEHOLDER), "no placeholder left")
                val named = Regex("""https?://[A-Za-z0-9.-]+/api/""").findAll(brief).map { it.value }.toSet()
                assertEquals(setOf("https://$host/api/"), named, "every address of the API is this portal's")
            }
        }
    }

    @Test
    fun `an unchanged brief is a 304 with nothing to read`() {
        `when`(agentApiService.servedPhases()).thenReturn(setOf("IMPLEMENT", "REVIEW"))
        val etag = call(get("/api/agent/brief")).getHeader("ETag")

        val again = call(get("/api/agent/brief").header("If-None-Match", etag!!))

        assertEquals(304, again.status)
        assertEquals("", again.contentAsString)
    }

    @Test
    fun `an agent whose phases no brief covers is told so`() {
        `when`(agentApiService.servedPhases()).thenReturn(setOf("DONE"))

        assertEquals(404, call(get("/api/agent/brief")).status)
    }

    @Test
    fun `people read a brief by its key`() {
        val response = call(get("/api/delivery/agents/briefs/qa"))

        assertEquals(200, response.status)
        assertTrue(response.getContentAsString(Charsets.UTF_8).startsWith("# Cruise external agent — the QA brief"))
    }

    @Test
    fun `an unknown brief is a 404`() {
        assertEquals(404, call(get("/api/delivery/agents/briefs/nope")).status)
    }
}
