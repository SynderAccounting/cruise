package com.synder.cruise.security.domain

/** Where a role is held: on the person across the portal, on their membership of an organization, or in one project. */
enum class RoleScope {
    PLATFORM,
    ORG,
    PROJECT,
}
