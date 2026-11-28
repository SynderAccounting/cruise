package com.synder.cruise.tenancy

import java.util.UUID
import org.hibernate.context.spi.CurrentTenantIdentifierResolver

/**
 * The project Hibernate opens a session for: the current tenant's; [Tenant.NO_PROJECT] with none set, and for work that
 * runs as nobody ([TenantContext.runAsNobody]) — reads see nothing, inserts fail.
 * [Tenant.PLATFORM]'s id is the root, which Hibernate filters by nothing.
 *
 * It reads the thread-local only, no repository: Hibernate builds it with the EntityManagerFactory, before any
 * repository exists. A session keeps the tenant it was opened with, so the context must be set before the transaction
 * starts — the filters, jobs and hand-overs all set it around the work they start. [TenantSessionGuard] reports a
 * statement that runs while another tenant is set than the one its session opened with.
 */
class ProjectTenantIdentifierResolver : CurrentTenantIdentifierResolver<UUID> {
    override fun resolveCurrentTenantIdentifier(): UUID = TenantContext.get()?.projectId ?: Tenant.NO_PROJECT

    override fun validateExistingCurrentSessions(): Boolean = false

    override fun isRoot(tenantId: UUID): Boolean = tenantId == Tenant.PLATFORM.projectId
}
