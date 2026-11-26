package com.synder.cruise.shared.controller

import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.JiraApiException
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.shared.exception.NotFoundException
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpInputMessage
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * These mappings exist so a failure tells the operator what to fix. Without them the advice's catch-all
 * reduced upstream refusals and permission denials alike to "an internal error occurred".
 */
class ErrorHandlingControllerAdviceTest {
    private val advice = ErrorHandlingControllerAdvice()

    @Test
    fun `an upstream refusal answers 502 with the service's own words`() {
        val response =
            advice.handleIntegrationFailure(
                JiraApiException("""searchIssues failed (400): The value 'Ready for Dev' does not exist for the field 'status'."""),
            )

        assertEquals(HttpStatus.BAD_GATEWAY, response.statusCode)
        assertTrue(response.body!!.message.contains("does not exist for the field 'status'"), "the reason survives")
        assertTrue(response.body!!.message.startsWith("[Jira]"), "the failing service is named")
    }

    @Test
    fun `a missing integration setting is reported, not hidden`() {
        val response =
            advice.handleIntegrationFailure(
                IntegrationException("CredentialResolver", "Settings key 'JIRA_URL' has empty value — configure it in Settings"),
            )

        assertEquals(HttpStatus.BAD_GATEWAY, response.statusCode)
        assertTrue(response.body!!.message.contains("JIRA_URL"), "the setting to fix is named")
    }

    /** An organization's address Cruise does not reach is a conflict with its settings, said as it is: no 502. */
    @Test
    fun `a refused outbound address answers 409 with its sentence`() {
        val sentence = "Cruise only reaches public https addresses for Acme Ltd: jira.internal resolves to 10.0.0.5"

        val response = advice.handleRefusedAddress(OutboundAddressRefused(sentence))

        assertEquals(HttpStatus.CONFLICT, response.statusCode)
        assertEquals(sentence, response.body!!.message)
    }

    @Test
    fun `a wrong password answers 401 without saying which half was wrong`() {
        val response = advice.handleAuthenticationFailure(BadCredentialsException("Ungültige Anmeldedaten"))

        assertEquals(HttpStatus.UNAUTHORIZED, response.statusCode)
        assertEquals("Invalid email or password.", response.body!!.message)
    }

    @Test
    fun `an unknown account is indistinguishable from a wrong password`() {
        val unknown = advice.handleAuthenticationFailure(UsernameNotFoundException("User not found: ghost@acme.example"))
        val wrongPassword = advice.handleAuthenticationFailure(BadCredentialsException("Bad credentials"))

        assertEquals(wrongPassword.body!!.message, unknown.body!!.message, "the response must not enable account enumeration")
        assertEquals(false, unknown.body!!.message.contains("ghost@acme.example"), "the attempted account is not echoed")
    }

    @Test
    fun `a denial answers 403, not 500`() {
        val response = advice.handleAccessDenied(AccessDeniedException("This chat session belongs to another user"))

        assertEquals(HttpStatus.FORBIDDEN, response.statusCode)
        assertEquals("This chat session belongs to another user", response.body!!.message)
    }

    @Test
    fun `a state guard answers 409`() {
        val response = advice.handleIllegalState(IllegalStateException("Phase is already running"))

        assertEquals(HttpStatus.CONFLICT, response.statusCode)
        assertEquals("Phase is already running", response.body!!.message)
    }

    /**
     * Every findOrThrow in the app raises this. Unmapped, they all answered "an internal error occurred" —
     * which reads as "the portal is broken" for what is really a stale id, and hides which id it was.
     */
    @Test
    fun `a missing resource answers 404 and names what was not found`() {
        val response = advice.handleNotFound(NotFoundException("Delivery task not found: 6f1c2f9e-0b2a-4a1e-9f3d-2c5e7a1b8d40"))

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
        assertTrue(response.body!!.message.contains("Delivery task not found"), "the operator learns what is missing")
        assertTrue(response.body!!.message.contains("6f1c2f9e"), "and which one")
    }

    /**
     * A body the server cannot read is the caller's problem, and the reason is the whole diagnosis. As a 500
     * it read as "the portal is broken" and cost a full debugging session to trace back to one JSON field.
     */
    @Test
    fun `an unreadable request body answers 400 and names the field`() {
        val response =
            advice.handleUnreadableBody(
                HttpMessageNotReadableException(
                    "JSON parse error: Cannot map `null` into type `boolean`",
                    IllegalArgumentException(
                        """Cannot map `null` into type `boolean` (through reference chain: ChatApproveRequest["attachSummary"])""",
                    ),
                    emptyBody(),
                ),
            )

        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        assertTrue(response.body!!.message.contains("attachSummary"), "the offending field is named")
    }

    private fun emptyBody(): HttpInputMessage =
        object : HttpInputMessage {
            override fun getBody() = ByteArrayInputStream(ByteArray(0))

            override fun getHeaders() = HttpHeaders()
        }

    /**
     * The whole external-agent API answers in these. Swallowed by the catch-all, a 403 "not registered for
     * this phase", a 404 "unknown task" and a 409 "not deployed yet" all reached the agent as the same
     * unreadable 500, and it had no way to tell whether to retry, fix its call or stop.
     */
    @Test
    fun `a refusal keeps its own status and its own reason`() {
        val response = advice.handleResponseStatus(ResponseStatusException(HttpStatus.CONFLICT, "ACME-77 has not been deployed yet"))

        assertEquals(HttpStatus.CONFLICT, response.statusCode)
        assertEquals("ACME-77 has not been deployed yet", response.body!!.message)
    }

    @Test
    fun `a denial from the agent registry stays a 403 the agent can act on`() {
        val response = advice.handleResponseStatus(ResponseStatusException(HttpStatus.FORBIDDEN, "this agent is not enabled for TESTING"))

        assertEquals(HttpStatus.FORBIDDEN, response.statusCode)
        assertTrue(response.body!!.message.contains("TESTING"), "the phase it lacks is named")
    }

    @Test
    fun `a refusal thrown without a reason still names its status`() {
        val response = advice.handleResponseStatus(ResponseStatusException(HttpStatus.NOT_FOUND))

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
        assertTrue(response.body!!.message.contains("404"), "an empty body would say nothing at all")
    }

    /**
     * What an unknown /api path raises in the real app: the static-resource handler serves every path and finds nothing. Its own
     * wording ("No static resource …") would send an API caller looking for a file.
     */
    @Test
    fun `an unknown path answers 404 and names the endpoint it asked for`() {
        val response = advice.handleGenericException(NoResourceFoundException(HttpMethod.GET, "/api/delivery/nope", "api/delivery/nope"))

        assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
        assertEquals("No endpoint GET /api/delivery/nope.", response.body!!.message)
    }

    @Test
    fun `an unexpected failure stays a generic 500`() {
        val response = advice.handleGenericException(RuntimeException("npe somewhere deep"))

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.statusCode)
        assertTrue(response.body!!.message.contains("internal error"), "internals are not leaked")
    }
}
