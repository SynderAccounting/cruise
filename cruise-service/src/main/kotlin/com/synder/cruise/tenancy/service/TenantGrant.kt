package com.synder.cruise.tenancy.service

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantAuthorities

/** What one request runs as: its tenant (none for a person in no organization) and the roles it holds there. */
data class TenantGrant(
    val tenant: Tenant?,
    val roles: Set<String>,
    val member: Boolean,
) {
    companion object {
        /** A request that runs as nobody: no tenant, no roles but the account's platform roles ([TenantAuthorities]). */
        val NOBODY = TenantGrant(tenant = null, roles = emptySet(), member = false)
    }
}
