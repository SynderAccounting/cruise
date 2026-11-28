package com.synder.cruise.security

import jakarta.servlet.http.HttpServletResponse
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.transaction.TransactionException

/**
 * A refusal in the API's error shape, `{"message": ..., "errors": null}`, with the reason's [code] for the client when
 * there is one. The body is written by hand: no ObjectMapper, so the Jackson 2 / Jackson 3 split cannot change its shape.
 */
internal fun HttpServletResponse.writeApiError(
    status: HttpStatus,
    message: String,
    code: String? = null,
) {
    this.status = status.value()
    contentType = MediaType.APPLICATION_JSON_VALUE
    characterEncoding = Charsets.UTF_8.name()
    val codeField = code?.let { ""","code":"${jsonText(it)}"""" }.orEmpty()
    writer.write("""{"message":"${jsonText(message)}"$codeField,"errors":null}""")
    writer.flush()
}

/** The code of a 503 answered because the service's database is out of reach or overloaded. */
internal const val SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE"

/**
 * Whether [failure] means the service's database is out of reach or overloaded, which says nothing about the caller: no
 * connection to be had ([DataAccessResourceFailureException], `CannotGetJdbcConnectionException` among them); a failure
 * that may pass if tried again, such as a query timed out, a lock not acquired or a deadlock lost
 * ([TransientDataAccessException]); one a reconnect may cure ([RecoverableDataAccessException]); or a transaction that
 * cannot begin or end ([TransactionException], `CannotCreateTransactionException` among them).
 *
 * Any other [DataAccessException] — a constraint or a value the database rejects, a result of the wrong size, bad SQL —
 * is a data error: it tells about the request or the code, not about the database's health, so it is no reason to say
 * the service is unavailable, and keeps the answer any other failure gets.
 */
internal fun isInfrastructureFailure(failure: Throwable): Boolean =
    failure is DataAccessResourceFailureException ||
        failure is TransientDataAccessException ||
        failure is RecoverableDataAccessException ||
        failure is TransactionException

/**
 * 503 in the API's error shape, for a caller who could not be checked because of an [isInfrastructureFailure]: who they
 * are is unknown, not refused. Answered 401 instead, the outage would never show as a 5xx to whatever watches for one,
 * every failed call would cost the client a token refresh, and the CLI, refused again after refreshing, would drop its
 * stored login.
 */
internal fun HttpServletResponse.writeServiceUnavailable() =
    writeApiError(HttpStatus.SERVICE_UNAVAILABLE, "The service is temporarily unavailable", SERVICE_UNAVAILABLE)

/** The characters a JSON string may not hold as they are. */
private val CONTROL_CHARACTERS = Regex("[\\u0000-\\u001f]")

/** [text] as the inside of a JSON string: an organization's name may hold a quote. */
private fun jsonText(text: String): String =
    text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace(CONTROL_CHARACTERS, " ")
