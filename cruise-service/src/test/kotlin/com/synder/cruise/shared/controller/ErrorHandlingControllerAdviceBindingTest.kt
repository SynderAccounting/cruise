package com.synder.cruise.shared.controller

import com.jayway.jsonpath.JsonPath
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.shared.exception.TooManyRequestsException
import com.synder.cruise.sources.collector.NoPortalClone
import java.time.Duration
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * A request Spring cannot bind, or one the rate limiter turns away, is the caller's to fix or to wait out. Both fell
 * through to the advice's catch-all and answered 500 "an internal error occurred", which reads as "the portal is
 * broken". These run Spring MVC's own binding against the real advice, so each exception is the one Spring raises.
 */
class ErrorHandlingControllerAdviceBindingTest {
    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(BindingFixtureController())
            .setControllerAdvice(ErrorHandlingControllerAdvice())
            .build()

    @Test
    fun `an unknown value in an enum list filter answers 400 and names it and the accepted values`() {
        val response = call(get("/fixture/tasks").param("phase", "IMPLEMENT", "BOGUS"))

        assertEquals(400, response.status)
        val message = messageOf(response)
        assertTrue(message.contains("\"BOGUS\""), "the rejected value is named: $message")
        assertFalse(message.contains("\"IMPLEMENT"), "the accepted one is not blamed: $message")
        assertTrue(message.contains("phase"), "the parameter is named: $message")
        assertTrue(message.contains("REVIEW"), "the accepted values are listed: $message")
    }

    @Test
    fun `an unknown enum in the path answers 400 and lists the accepted values`() {
        val response = call(get("/fixture/phases/NOPE"))

        assertEquals(400, response.status)
        val message = messageOf(response)
        assertTrue(message.contains("\"NOPE\""), "the rejected value is named: $message")
        assertTrue(message.contains("IMPLEMENT"), "the accepted values are listed: $message")
    }

    @Test
    fun `a malformed id answers 400 and says what was expected`() {
        val response = call(get("/fixture/tasks/not-a-uuid"))

        assertEquals(400, response.status)
        val message = messageOf(response)
        assertTrue(message.contains("\"not-a-uuid\""), "the rejected value is named: $message")
        assertTrue(message.contains("UUID"), "the expected type is named: $message")
    }

    @Test
    fun `a tripped rate limit answers 429, not 500, and says when to come back`() {
        val response = call(get("/fixture/limited"))

        assertEquals(429, response.status)
        assertEquals("42", response.getHeader("Retry-After"))
        assertTrue(messageOf(response).contains("Too many requests"))
        assertTrue(messageOf(response).contains("42 seconds"), messageOf(response))
    }

    @Test
    fun `a required parameter left out answers 400 and names it`() {
        val response = call(get("/fixture/needs"))

        assertEquals(400, response.status)
        assertTrue(messageOf(response).contains("'q'"), messageOf(response))
    }

    @Test
    fun `a method the endpoint does not take answers 405 and says which it takes`() {
        val response = call(post("/fixture/needs").param("q", "x"))

        assertEquals(405, response.status)
        assertTrue(messageOf(response).contains("POST"), messageOf(response))
        assertEquals("GET", response.getHeader("Allow"))
    }

    @Test
    fun `a path no endpoint serves answers 404 and names it`() {
        val response = call(get("/fixture/nowhere"))

        assertEquals(404, response.status)
        assertTrue(messageOf(response).contains("/fixture/nowhere"), messageOf(response))
    }

    @Test
    fun `a body in a type the endpoint does not read answers 415`() {
        val response = call(post("/fixture/json").contentType(MediaType.TEXT_PLAIN).content("hello"))

        assertEquals(415, response.status)
        assertTrue(messageOf(response).contains("text/plain"), messageOf(response))
    }

    /**
     * The source archive of a repository the portal keeps no clone of answers 409 with its sentence and the
     * code NO_PORTAL_CLONE — its own handler, not the plain 409 every other IllegalStateException gets.
     */
    @Test
    fun `a repository the portal keeps no clone of answers 409 NO_PORTAL_CLONE, saying where to clone it`() {
        val response = call(get("/fixture/no-clone"))

        assertEquals(409, response.status)
        assertEquals("Clone git@github.com:acme/web.git at 9f2c1e7 — this organization's code isn't kept on Cruise", messageOf(response))
        assertEquals("NO_PORTAL_CLONE", JsonPath.read<String>(response.getContentAsString(Charsets.UTF_8), "$.code"))
    }

    private fun call(request: MockHttpServletRequestBuilder): MockHttpServletResponse = mvc.perform(request).andReturn().response

    private fun messageOf(response: MockHttpServletResponse): String = JsonPath.read(response.getContentAsString(Charsets.UTF_8), "$.message")
}

@RestController
class BindingFixtureController {
    @GetMapping("/fixture/tasks")
    fun tasks(
        @RequestParam(required = false) phase: List<DeliveryPhase>?,
    ): String = "ok"

    @GetMapping("/fixture/phases/{phase}")
    fun phase(
        @PathVariable phase: DeliveryPhase,
    ): String = "ok"

    @GetMapping("/fixture/tasks/{id}")
    fun task(
        @PathVariable id: UUID,
    ): String = "ok"

    @GetMapping("/fixture/limited")
    fun limited(): String = throw TooManyRequestsException(Duration.ofMillis(41_200))

    @GetMapping("/fixture/no-clone")
    fun noClone(): String = throw NoPortalClone("web", "git@github.com:acme/web.git", "9f2c1e7")

    @GetMapping("/fixture/needs")
    fun needs(
        @RequestParam q: String,
    ): String = q

    @PostMapping("/fixture/json", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun json(
        @RequestBody body: Map<String, String>,
    ): String = "ok"
}
