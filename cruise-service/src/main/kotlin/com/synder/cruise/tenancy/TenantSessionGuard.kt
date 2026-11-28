package com.synder.cruise.tenancy

import mu.KotlinLogging
import org.hibernate.SessionEventListener

private val logger = KotlinLogging.logger {}

/**
 * Hibernate fixes a session's tenant when the session opens ([ProjectTenantIdentifierResolver]). A tenant set after that —
 * `TenantContext.run` or [Tenancy.asPlatform] inside a `@Transactional` method — changes nothing for the session's
 * statements, and [MissingTenantInspector] stays quiet because a tenant is set. This guard catches that: Hibernate
 * creates one per session, as the session opens and on the thread that opens it, so it remembers the tenant set then —
 * and whether the thread ran as nobody ([TenantContext.runAsNobody]) — and reports a statement prepared while a different
 * one is set — once per calling chain ([OncePerCaller]). Any change counts, from no tenant to a project included; so does
 * one between nobody and no tenant set, which both resolve to no project but are not the same choice. It only reports;
 * the statement runs as the session's tenant, exactly as without the guard.
 *
 * Registered by class name ([HibernateTenancyConfig]): Hibernate builds it with its no-argument constructor, so it
 * reports through the companion's [warn].
 */
class TenantSessionGuard : SessionEventListener {
    private val openedAs: TenantSnapshot = TenantContext.snapshot()

    override fun jdbcPrepareStatementStart() {
        val current = TenantContext.snapshot()
        if (current != openedAs) {
            reports.report(FINDING) { chain ->
                "A statement ran with ${describe(current)} set, in a session opened with ${describe(openedAs)}, from $chain — " +
                    "Hibernate keeps the tenant a session opened with: set the tenant before the transaction starts"
            }
        }
    }

    companion object {
        private const val FINDING = "tenant changed in an open session"

        /** Where a mismatch is reported: the log. A test swaps in its own function and puts this one back. */
        @Volatile
        internal var warn: (String) -> Unit = { message -> logger.warn { message } }

        private val reports = OncePerCaller(warn = { message -> warn(message) })

        /** [snapshot] as the guard's report names it: nobody, or its tenant ([Tenant.describe]). */
        private fun describe(snapshot: TenantSnapshot): String = if (snapshot.nobody) "nobody" else Tenant.describe(snapshot.tenant)
    }
}
