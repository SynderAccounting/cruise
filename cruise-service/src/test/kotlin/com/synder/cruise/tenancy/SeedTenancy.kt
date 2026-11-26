package com.synder.cruise.tenancy

import java.util.UUID

/**
 * The organization and the project the tests' database starts with (test-changelog/seed-organization.sql): an example
 * company's, with ids fixed there. The portal itself creates no organization — these are the tests' own, and the tests
 * written before organizations existed run as this project.
 */
object SeedTenancy {
    val ORG_ID: UUID = UUID.fromString("00000000-0000-4000-8000-00000000c10b")
    val PROJECT_ID: UUID = UUID.fromString("00000000-0000-4000-8000-0000000005d0")
}
