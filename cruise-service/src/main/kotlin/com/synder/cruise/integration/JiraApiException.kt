package com.synder.cruise.integration

class JiraApiException(
    message: String,
    cause: Throwable? = null,
) : IntegrationException("Jira", message, cause)
