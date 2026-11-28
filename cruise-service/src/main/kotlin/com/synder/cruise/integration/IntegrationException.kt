package com.synder.cruise.integration

/**
 * Base exception for all integration failures.
 */
open class IntegrationException(
    val service: String,
    message: String,
    cause: Throwable? = null,
) : RuntimeException("[$service] $message", cause)
