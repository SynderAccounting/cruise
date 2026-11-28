package com.synder.cruise.delivery.service

import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * [OrganizationSessionLimits] as the organization's row has it now: read at every claim of a slot — a claim is rare, and a
 * platform admin's change counts at the next one, with nothing to forget. A row that cannot be read is no limit of its
 * own, said in the log: the server's limit still holds, and a database that does not answer stops far more than this.
 *
 * A stored limit below 1 — which the database refuses (`ck_organizations_session_limit`), and the admin page
 * never sends — reads as 1, not as no limit: a number that went wrong holds the organization to the least, never frees it
 * from its limit.
 */
@Component
class OrganizationSessionLimitsFromRows(
    private val organizations: OrganizationRepository,
) : OrganizationSessionLimits {
    override fun of(orgId: UUID): Int? =
        try {
            organizations
                .findById(orgId)
                .orElse(null)
                ?.sessionLimit
                ?.coerceAtLeast(1)
        } catch (e: Exception) {
            logger.warn { "Could not read the session limit of organization $orgId — only the server's holds for now: ${e.message}" }
            null
        }
}
