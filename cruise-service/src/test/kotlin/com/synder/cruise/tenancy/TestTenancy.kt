package com.synder.cruise.tenancy

/** A [Tenancy] for unit tests, and the tenant of the seed project, which the tests written before organizations run as. */
object TestTenancy {
    /** The seed project ([SeedTenancy]) as a tenant, with the storage key the tests' database gives it. */
    val SEED: Tenant = Tenant(SeedTenancy.ORG_ID, SeedTenancy.PROJECT_ID, storageKey = "seed-seed")

    /** One live project, [tenant], and no database. The current tenant is the thread's ([TenantContext]), as in the portal. */
    fun single(tenant: Tenant = SEED): Tenancy =
        Tenancy(
            liveTenants = { listOf(tenant) },
            projectTenant = { id -> tenant.takeIf { it.projectId == id } },
        )
}
