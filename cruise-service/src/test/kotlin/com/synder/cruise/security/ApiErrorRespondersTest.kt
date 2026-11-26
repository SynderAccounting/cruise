package com.synder.cruise.security

import com.fasterxml.jackson.databind.ObjectMapper
import java.sql.SQLException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.IncorrectResultSizeDataAccessException
import org.springframework.dao.QueryTimeoutException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.BadSqlGrammarException
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException
import org.springframework.transaction.CannotCreateTransactionException

class ApiErrorRespondersTest {
    @Test
    fun `entry point answers 401 with a JSON message and a bearer challenge`() {
        val response = MockHttpServletResponse()

        ApiAuthenticationEntryPoint().commence(
            MockHttpServletRequest("GET", "/api/auth/me"),
            response,
            InsufficientAuthenticationException("none"),
        )

        assertThat(response.status).isEqualTo(401)
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer")
        assertThat(response.contentType).startsWith("application/json")
        assertThat(response.contentAsString).isEqualTo("""{"message":"Authentication required","errors":null}""")
        assertThat(response.redirectedUrl).isNull()
    }

    @Test
    fun `access denied handler answers 403 with a JSON message`() {
        val response = MockHttpServletResponse()

        ApiAccessDeniedHandler().handle(
            MockHttpServletRequest("GET", "/api/agent/implement/available"),
            response,
            AccessDeniedException("no"),
        )

        assertThat(response.status).isEqualTo(403)
        assertThat(response.contentType).startsWith("application/json")
        assertThat(response.contentAsString).isEqualTo("""{"message":"Access denied","errors":null}""")
    }

    /** A refusal's message may name an organization, and an organization's name may hold a quote. */
    @Test
    fun `a refusal names its reason's code, and what it says stays inside its JSON strings`() {
        val response = MockHttpServletResponse()

        response.writeApiError(HttpStatus.FORBIDDEN, "Acme \"West\" \\ North\nis suspended\u0007", code = "ORG_NOT_ACTIVE")

        assertThat(response.status).isEqualTo(403)
        assertThat(response.contentType).startsWith("application/json")
        val body = ObjectMapper().readTree(response.contentAsString)
        assertThat(body.fieldNames().asSequence().toList()).containsExactly("message", "code", "errors")
        assertThat(body["message"].asText()).isEqualTo("Acme \"West\" \\ North is suspended ")
        assertThat(body["code"].asText()).isEqualTo("ORG_NOT_ACTIVE")
        assertThat(body["errors"].isNull).isTrue()
    }

    /** 503 is for a database out of reach or overloaded; a data error tells about the request or the code, and is no outage. */
    @Test
    fun `only an unreachable or overloaded database is an infrastructure failure`() {
        val outages =
            listOf(
                CannotGetJdbcConnectionException("Failed to obtain JDBC Connection"),
                DataAccessResourceFailureException("connection reset"),
                QueryTimeoutException("canceling statement due to statement timeout"),
                CannotAcquireLockException("could not obtain lock"),
                RecoverableDataAccessException("connection lost, reconnect"),
                CannotCreateTransactionException("Could not open JPA EntityManager for transaction"),
            )
        val dataErrors =
            listOf(
                DataIntegrityViolationException("invalid byte sequence for encoding \"UTF8\": 0x00"),
                IncorrectResultSizeDataAccessException(1, 2),
                BadSqlGrammarException("lookup", "select", SQLException("syntax error", "42601")),
                IllegalStateException("not the database at all"),
            )

        assertThat(outages.filterNot(::isInfrastructureFailure)).isEmpty()
        assertThat(dataErrors.filter(::isInfrastructureFailure)).isEmpty()
    }
}
