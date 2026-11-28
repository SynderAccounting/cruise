package com.synder.cruise.tenancy.domain

/**
 * Where an invitation stands: PENDING until the addressee accepts or declines it, a manager revokes it, or it is
 * found past its expiry — then EXPIRED, written lazily by the request that meets it and by the daily sweep. A PENDING one
 * past its expiry is read as EXPIRED everywhere ([OrgInvitation.statusAt]), so the sweep is housekeeping, not correctness.
 */
enum class InvitationStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    REVOKED,
    EXPIRED,
}
