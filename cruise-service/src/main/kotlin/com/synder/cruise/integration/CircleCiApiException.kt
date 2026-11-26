package com.synder.cruise.integration

class CircleCiApiException(
    message: String,
    cause: Throwable? = null,
) : IntegrationException("CircleCI", message, cause)
