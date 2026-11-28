package com.synder.cruise.integration

/**
 * A connection's check that failed and can say why: [message] is the whole sentence, written for whoever looks at the
 * connection — what is wrong and what to do — and names no secret and no address, so the Dashboard shows it to every member
 * of the project, not to managers alone.
 */
class ConnectionCheckFailed(
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
