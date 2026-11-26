package com.synder.cruise.integration.cloudwatch

import com.synder.cruise.integration.IntegrationException

/** A window longer than the section lets a query scan: it is not queried at all. */
class WindowTooLong(
    message: String,
) : IntegrationException("CloudWatch", message)
