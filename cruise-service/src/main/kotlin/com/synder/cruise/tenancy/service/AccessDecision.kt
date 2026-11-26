package com.synder.cruise.tenancy.service

sealed interface AccessDecision {
    data class Granted(
        val grant: TenantGrant,
    ) : AccessDecision

    data class Refused(
        val refusal: TenantRefusal,
    ) : AccessDecision
}
