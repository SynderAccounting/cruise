package com.synder.cruise.delivery.domain

/** How a delivery task entered the portal. */
enum class TaskSource {
    JIRA,
    SLACK,

    /** Made in Cruise itself — the New task form, its API, Chat or the CLI. */
    CRUISE,

    /** A GitHub issue the project's GitHub intake took. */
    GITHUB,
}
