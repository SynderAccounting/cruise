package com.synder.cruise.delivery.service

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.stereotype.Component

/**
 * Whether the open project has QA. Two switches decide it, and both are off or follow by default, so QA is nowhere until
 * someone turns it on: the organization's — `organizations.qa_enabled`, off unless turned on for it by a platform
 * administrator or by its own manager — and the project's, `projects.qa_enabled`, which follows the organization
 * unless QA was switched off for the project. On the organization's own pages, where no project is open, it is the
 * organization's alone.
 *
 * Without it: every task is dev-tested (no QA phase, REVIEW closes it — [DeliveryPhasesResolver]), the QA hand-over does
 * not run, and the QA endpoints, the QA agents and the QA settings answer [QaNotAvailable].
 *
 * Read fresh — a row or two by their keys — wherever QA is asked about: none of those places is a hot path, and a switch
 * then counts at once. No organization open (the platform's own work) is no QA.
 */
@Component
class QaFeature(
    private val tenants: TenantSource,
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
) {
    fun enabled(): Boolean = refusal() == null

    /** Throws [QaNotAvailable], saying which switch is off, unless the open project has QA. */
    fun require() {
        refusal()?.let { throw QaNotAvailable(it) }
    }

    /** Why there is no QA here — which switch is off; null where there is. */
    private fun refusal(): String? {
        val tenant = tenants.current()?.takeUnless { it.isPlatform } ?: return QaNotAvailable.MESSAGE
        if (!organizations.findById(tenant.orgId).map { it.qaEnabled }.orElse(false)) return QaNotAvailable.MESSAGE
        val projectId = tenant.projectId?.takeUnless { it == Tenant.NO_PROJECT } ?: return null
        return if (projects.findById(projectId).map { it.qaEnabled }.orElse(false)) null else QaNotAvailable.OFF_FOR_PROJECT
    }
}
