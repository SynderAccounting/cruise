package com.synder.cruise.shared.controller

import com.synder.cruise.delivery.service.TaskActionRefusal
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationNotAvailable
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.service.AdminRefusal
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.shared.dto.ErrorResponseDto
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.exception.TooManyRequestsException
import com.synder.cruise.sources.collector.NoPortalClone
import mu.KotlinLogging
import org.springframework.core.ResolvableType
import org.springframework.core.convert.ConversionFailedException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.ErrorResponse
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.resource.NoResourceFoundException

private val logger = KotlinLogging.logger {}

/** How much of a refused query or path value is echoed back: enough to recognise it, never a pasted document. */
private const val MAX_ECHOED_VALUE = 100

/** The code of an upload larger than the server takes. */
private const val UPLOAD_TOO_LARGE = "UPLOAD_TOO_LARGE"

@RestControllerAdvice
class ErrorHandlingControllerAdvice {
    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidationErrors(ex: MethodArgumentNotValidException): ResponseEntity<ErrorResponseDto> {
        val errors = ex.bindingResult.fieldErrors.associate { it.field to (it.defaultMessage ?: "Invalid") }
        return ResponseEntity.badRequest().body(
            ErrorResponseDto(message = "Validation failed", errors = errors),
        )
    }

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ResponseEntity<ErrorResponseDto> =
        ResponseEntity.badRequest().body(
            ErrorResponseDto(message = ex.message ?: "Bad request"),
        )

    /**
     * A request body the server cannot read is a bad request, and the reason is the entire diagnosis — which
     * field, and what was wrong with it. Unmapped, it answered "an internal error occurred" from *before* the
     * controller ran: nothing happened, nothing was audited, and nothing said why.
     *
     * Only the most specific cause's first line is echoed. Jackson keeps the source snippet out of its
     * message by default (`INCLUDE_SOURCE_IN_LOCATION` is off), so this names the field without quoting the
     * payload back at the caller.
     */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadableBody(ex: HttpMessageNotReadableException): ResponseEntity<ErrorResponseDto> {
        logger.warn { "Unreadable request body: ${ex.message}" }
        val reason =
            ex.mostSpecificCause.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.trim()
                ?.take(300)
        return ResponseEntity.badRequest().body(
            ErrorResponseDto(
                message = if (reason.isNullOrBlank()) "Request body could not be read." else "Request body could not be read: $reason",
            ),
        )
    }

    /**
     * A query or path value Spring cannot turn into the parameter's type — an unknown phase in the list's filter, an
     * id that is not a UUID — is the caller's mistake. Unmapped, it answered "an internal error occurred", and the CLI
     * had to check its enum filters itself to say anything useful. The answer names the value refused (in a list, the
     * one element that failed) and what the parameter takes: every constant of an enum, else the type.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(ex: MethodArgumentTypeMismatchException): ResponseEntity<ErrorResponseDto> {
        val type = expectedType(ex)
        val expected =
            type?.takeIf { it.isEnum }?.enumConstants?.joinToString(", ", prefix = "one of ") { (it as Enum<*>).name }
                ?: type?.simpleName
                ?: "a different value"
        val message = "\"${rejectedValue(ex)}\" is not a valid ${ex.name} — expected $expected"
        logger.warn { "Refused a request: $message" }
        return ResponseEntity.badRequest().body(ErrorResponseDto(message = message))
    }

    /** The value that failed: for a list, the element Spring could not convert rather than the whole list. */
    private fun rejectedValue(ex: MethodArgumentTypeMismatchException): String {
        val value =
            generateSequence(ex.cause) { it.cause }
                .filterIsInstance<ConversionFailedException>()
                .lastOrNull()
                ?.value
                ?: ex.value
        val text = if (value is Array<*>) value.joinToString(",") else value.toString()
        return text.take(MAX_ECHOED_VALUE)
    }

    /** The type the parameter takes; for a list or an array, the type of its elements. */
    private fun expectedType(ex: MethodArgumentTypeMismatchException): Class<*>? {
        val type = ResolvableType.forMethodParameter(ex.parameter)
        return when {
            type.isArray -> type.componentType
            Collection::class.java.isAssignableFrom(type.toClass()) -> type.asCollection().getGeneric(0)
            else -> type
        }.resolve()
    }

    /**
     * A rate limit turning a call away (today the sign-in endpoints': login, token refresh, the OAuth code exchange) is
     * "slow down", not a server fault. As a 500 a client could not tell "wait and try again" from "the portal is broken";
     * the CLI reads 429 as the former, and the browser keeps its session on it. `Retry-After` says when, in whole seconds.
     */
    @ExceptionHandler(TooManyRequestsException::class)
    fun handleRateLimited(ex: TooManyRequestsException): ResponseEntity<ErrorResponseDto> {
        val seconds = maxOf(1, ex.retryAfter.seconds + if (ex.retryAfter.nano > 0) 1 else 0)
        logger.warn { "Rate limited: retry in ${seconds}s" }
        return ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, seconds.toString())
            .body(ErrorResponseDto(message = "Too many requests. Try again in $seconds seconds."))
    }

    /**
     * A stale id — a deleted task, a chat pointing at a task that no longer exists, a document that was never
     * written — is the caller's problem to see, not a server fault. Unmapped, all eleven findOrThrow sites in
     * the app answered "an internal error occurred", which says nothing about what to do next and sends
     * whoever hit it looking for a bug in the portal.
     */
    @ExceptionHandler(NotFoundException::class)
    fun handleNotFound(ex: NotFoundException): ResponseEntity<ErrorResponseDto> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(
            ErrorResponseDto(message = ex.message ?: "Not found"),
        )

    // A state guard ("QA is human-driven", "task already done", "phase already running", …) is a conflict
    // with the resource's current state, not a server fault — surface the real reason as 409, not a 500.
    @ExceptionHandler(IllegalStateException::class)
    fun handleIllegalState(ex: IllegalStateException): ResponseEntity<ErrorResponseDto> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(
            ErrorResponseDto(message = ex.message ?: "Conflict"),
        )

    /**
     * An integration the organization may not use — one the platform restricts and has not made available to it: its
     * settings written, or its connection tested. A conflict with what the organization has, said as it is, with a `code`
     * the pages tell it by.
     */
    @ExceptionHandler(IntegrationNotAvailable::class)
    fun handleIntegrationNotAvailable(ex: IntegrationNotAvailable): ResponseEntity<CodedErrorResponseDto> {
        logger.info { "Refused: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(CodedErrorResponseDto(message = ex.message.orEmpty(), code = IntegrationNotAvailable.CODE))
    }

    /**
     * An upstream refusal (Jira rejecting a JQL, GitHub 403) or a missing integration setting is not an
     * internal bug, and the catch-all below reduced both to "an internal error occurred" — leaving the
     * operator nothing to act on. Surface the real reason: these messages carry the failing service and
     * its own words, never credentials.
     */
    @ExceptionHandler(IntegrationException::class)
    fun handleIntegrationFailure(ex: IntegrationException): ResponseEntity<ErrorResponseDto> {
        logger.warn(ex) { "Integration failure (${ex.service}): ${ex.message}" }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(
            ErrorResponseDto(message = ex.message ?: "${ex.service} request failed"),
        )
    }

    /**
     * An organization's connection pointing at an address Cruise does not reach — not https, not a public address: a conflict with its settings, said as
     * it is, not a failure of the service it names (which [handleIntegrationFailure]
     * would answer 502).
     */
    @ExceptionHandler(OutboundAddressRefused::class)
    fun handleRefusedAddress(ex: OutboundAddressRefused): ResponseEntity<ErrorResponseDto> {
        logger.warn { "Outbound request refused: ${ex.message}" }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponseDto(message = ex.message))
    }

    /**
     * The source archive of a repository the portal keeps no clone of: a 409 whose sentence says where the
     * agent clones it and at which commit, with a `code` the agent tells it by from any other conflict.
     */
    @ExceptionHandler(NoPortalClone::class)
    fun handleNoPortalClone(ex: NoPortalClone): ResponseEntity<CodedErrorResponseDto> {
        logger.info { "Source archive refused: ${ex.message}" }
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(CodedErrorResponseDto(message = ex.message.orEmpty(), code = NoPortalClone.CODE))
    }

    /**
     * The platform admin panel's refusals: a project that is not archived, the last platform admin, a confirmation
     * typed wrong — each its status, with a `code` the pages tell it by and a sentence they show as it is.
     */
    @ExceptionHandler(AdminRefusal::class)
    fun handleAdminRefusal(ex: AdminRefusal): ResponseEntity<CodedErrorResponseDto> {
        logger.info { "Platform admin action refused (${ex.code}): ${ex.message}" }
        return ResponseEntity.status(ex.status).body(CodedErrorResponseDto(message = ex.message, code = ex.code))
    }

    /**
     * An upload larger than the server takes (`spring.servlet.multipart`), refused while the request is read, before any
     * controller: 413 with the limit, not a 500.
     */
    @ExceptionHandler(MaxUploadSizeExceededException::class)
    fun handleUploadTooLarge(ex: MaxUploadSizeExceededException): ResponseEntity<CodedErrorResponseDto> {
        val limit =
            ex.maxUploadSize
                .takeIf { it > 0 }
                ?.let { " (${it / (1024 * 1024)} MB at most)" }
                .orEmpty()
        logger.info { "Upload refused: larger than the server takes$limit" }
        return ResponseEntity
            .status(HttpStatus.CONTENT_TOO_LARGE)
            .body(CodedErrorResponseDto(message = "The file is larger than the server takes$limit", code = UPLOAD_TOO_LARGE))
    }

    /** A demo account's write to what it may only look at: 403, with the code that says so to a page and to a client. */
    @ExceptionHandler(DemoAccountRefusal::class)
    fun handleDemoAccountRefusal(ex: DemoAccountRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(CodedErrorResponseDto(message = ex.message.orEmpty(), code = DemoAccountRefusal.CODE))

    /** A task's Merge or Close as done refused: its status, a `code` the task page tells it by, and the sentence it shows. */
    @ExceptionHandler(TaskActionRefusal::class)
    fun handleTaskActionRefusal(ex: TaskActionRefusal): ResponseEntity<CodedErrorResponseDto> {
        logger.info { "Task action refused (${ex.code}): ${ex.message}" }
        return ResponseEntity.status(ex.status).body(CodedErrorResponseDto(message = ex.message, code = ex.code))
    }

    /**
     * A wrong password is not a server fault — it answered 500 "an internal error occurred", which reads as
     * "the portal is broken" to whoever is trying to log in.
     *
     * The body carries a fixed message rather than the exception's: Spring localises its own auth messages
     * (a German-locale JVM answers "Ungültige Anmeldedaten"), and the distinction between
     * "no such user" and "wrong password" would let anyone enumerate accounts. The real reason is logged.
     */
    @ExceptionHandler(AuthenticationException::class)
    fun handleAuthenticationFailure(ex: AuthenticationException): ResponseEntity<ErrorResponseDto> {
        logger.warn { "Authentication failed (${ex.javaClass.simpleName}): ${ex.message}" }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(
            ErrorResponseDto(message = "Invalid email or password."),
        )
    }

    // Without this the catch-all below turns every denial — a @PreAuthorize miss or an ownership check
    // inside a service — into a 500 with a misleading "internal error" message.
    @ExceptionHandler(AccessDeniedException::class)
    fun handleAccessDenied(ex: AccessDeniedException): ResponseEntity<ErrorResponseDto> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(
            ErrorResponseDto(message = ex.message ?: "You do not have access to this resource"),
        )

    /**
     * A [ResponseStatusException] already carries its answer: the status and the reason were both chosen at
     * the throw site. Unmapped, the catch-all below outranked it — Spring consults this advice before its own
     * `ResponseStatusExceptionResolver` — and reduced every one of them to a 500 "an internal error occurred".
     *
     * The external-agent API answers in nothing else, so an agent could not tell "you are not registered for
     * this phase" (403) from "no such task" (404) from "it has not been deployed yet" (409): all three arrived
     * as the same unreadable 500, and the agent had no way to know whether to retry, fix its call, or stop.
     */
    @ExceptionHandler(ResponseStatusException::class)
    fun handleResponseStatus(ex: ResponseStatusException): ResponseEntity<ErrorResponseDto> {
        val message = ex.reason ?: "Request refused (${ex.statusCode.value()})"
        // A 5xx thrown this way is still a server fault and worth the stack trace; a 4xx is the caller's problem.
        if (ex.statusCode.is5xxServerError) {
            logger.error(ex) { "Refused with ${ex.statusCode}: $message" }
        } else {
            logger.warn { "Refused with ${ex.statusCode}: $message" }
        }
        return ResponseEntity.status(ex.statusCode).body(ErrorResponseDto(message = message))
    }

    /**
     * The catch-all. Spring's own request errors arrive here too — a required parameter left out, a method the endpoint
     * does not take, a path no endpoint serves, a body type it does not read — because this advice outranks Spring's own
     * resolver. Each already carries its answer ([ErrorResponse]: 400, 405 with `Allow`, 404, 415 …) and its reason, and
     * keeps both: they must not reach the caller as 500 "an internal error occurred". Anything else is a server fault.
     */
    @ExceptionHandler(Exception::class)
    fun handleGenericException(ex: Exception): ResponseEntity<ErrorResponseDto> {
        if (ex is ErrorResponse) {
            val message =
                if (ex is NoResourceFoundException) {
                    // An unknown /api path lands in the static-resource handler, whose own wording would send an API caller
                    // looking for a file.
                    "No endpoint ${ex.httpMethod} /${ex.resourcePath.removePrefix("/")}."
                } else {
                    ex.body.detail ?: "Request refused (${ex.statusCode.value()})"
                }
            if (ex.statusCode.is5xxServerError) {
                logger.error(ex) { "Refused with ${ex.statusCode}: $message" }
            } else {
                logger.warn { "Refused with ${ex.statusCode}: $message" }
            }
            return ResponseEntity.status(ex.statusCode).headers(ex.headers).body(ErrorResponseDto(message = message))
        }
        logger.error(ex) { "Unhandled exception" }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
            ErrorResponseDto(message = "An internal error occurred. Please try again later."),
        )
    }
}
