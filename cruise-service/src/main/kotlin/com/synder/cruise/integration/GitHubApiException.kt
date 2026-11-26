package com.synder.cruise.integration

class GitHubApiException(
    message: String,
    cause: Throwable? = null,
) : IntegrationException("GitHub", message, cause)
