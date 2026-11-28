package com.synder.cruise.tenancy

/** Where code that needs the current tenant reads it: [Tenancy] in the portal, a fixed one in a test. */
fun interface TenantSource {
    /** The tenant the current work runs as; null when there is none. */
    fun current(): Tenant?
}
