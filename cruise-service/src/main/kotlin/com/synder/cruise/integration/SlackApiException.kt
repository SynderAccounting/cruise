package com.synder.cruise.integration

open class SlackApiException(
    message: String,
    cause: Throwable? = null,
) : IntegrationException("Slack", message, cause)
