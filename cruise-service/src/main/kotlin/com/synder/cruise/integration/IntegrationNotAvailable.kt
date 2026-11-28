package com.synder.cruise.integration

/**
 * An integration an organization may not use (409, [CODE]): one the platform restricts and has not enabled for it. Its
 * settings are not on the organization's pages, and a write of one is refused with this.
 */
class IntegrationNotAvailable(
    val integration: Integration,
) : IllegalStateException(
        "${integration.title} is not available for this organization: the platform's administrator makes it available to " +
            "chosen organizations",
    ) {
    companion object {
        const val CODE = "INTEGRATION_NOT_AVAILABLE"
    }
}
