package com.synder.cruise.tenancy

/**
 * What a thread runs as, captured to run work later or on another thread as the same ([TenantContext.snapshot],
 * [TenantContext.runAs]): its [tenant] — none for null — or, when [nobody], nobody: no tenant, by choice. Carrying the
 * tenant alone would turn nobody into "no tenant set", which tenancy's reports name as a path someone forgot to give one.
 */
data class TenantSnapshot(
    val tenant: Tenant?,
    val nobody: Boolean,
)
