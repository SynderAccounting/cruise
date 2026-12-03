package com.synder.cruise.tenancy

import java.util.UUID

/**
 * Whose work a thread is doing: an organization, and the project inside it when there is one. [storageKey] is the
 * project's directory under the repositories' base, `.projects/{storageKey}`; empty while no project is named.
 */
data class Tenant(
    val orgId: UUID,
    val projectId: UUID?,
    val storageKey: String = "",
) {
    /** True for [PLATFORM]: the platform reading across every project. */
    val isPlatform: Boolean get() = this == PLATFORM

    companion object {
        /** The id no project has: a read under it sees nothing, and an insert under it fails on the foreign key. */
        val NO_PROJECT: UUID = UUID(0L, 0L)

        /** The platform's own tenant. Hibernate treats its id as the root: no project filter at all. */
        val PLATFORM: Tenant = Tenant(UUID(0L, 1L), UUID(0L, 1L))

        /** [tenant] as tenancy's reports name it ([TenantContext], [TenantSessionGuard]). */
        internal fun describe(tenant: Tenant?): String =
            when {
                tenant == null -> "no tenant"
                tenant.isPlatform -> "the platform"
                tenant.projectId == null -> "organization ${tenant.orgId} and no project"
                else -> "project ${tenant.projectId}"
            }
    }
}
