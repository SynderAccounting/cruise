package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The QA bug fixes' locks, one per project: a project's fixes run one session at a time, and projects side by side.
 *
 * What a project decides under its lock is the database's part alone: which of its fixes starts next, and whether a fix is
 * complete. The slow part after either — the bug read from Jira, its screenshots, the worktrees and the session's start; the
 * bug's move in Jira and the worktrees' release — runs once the lock is let go, so it holds up no other project, and no
 * other decision of its own project.
 *
 * A fix picked to start counts as running while it is prepared: its project picks no other until it has started or given
 * up ([released]). A pick asked for meanwhile — a session that ended at once asks for the next fix — is not lost:
 * [released] says so, and the caller picks again.
 *
 * The project is the tenant of the calling thread ([TenantContext]); work with none shares one lock.
 */
internal class BugFixLocks {
    private val locks = ConcurrentHashMap<UUID, ReentrantLock>()

    /** The fix each project is preparing, by project. */
    private val preparing = ConcurrentHashMap<UUID, UUID>()

    /** The projects asked for their next fix while one of theirs was being prepared. */
    private val askedMeanwhile = ConcurrentHashMap.newKeySet<UUID>()

    /** Runs [block] holding the current project's lock. */
    fun <T> withProjectLock(block: () -> T): T = locks.computeIfAbsent(project()) { ReentrantLock() }.withLock(block)

    /**
     * Under the current project's lock, [pick]s the project's next fix to start, which counts as being prepared until
     * [released] — or none, without asking [pick], while another of its fixes is being prepared.
     */
    fun claimNext(pick: () -> DeliveryBugFix?): DeliveryBugFix? =
        withProjectLock {
            val project = project()
            if (preparing.containsKey(project)) {
                askedMeanwhile += project
                null
            } else {
                pick()?.also { preparing[project] = it.id!! }
            }
        }

    /** [fix], picked by [claimNext], has started or given up. Answers whether its project's next fix was asked for meanwhile. */
    fun released(fix: DeliveryBugFix): Boolean =
        withProjectLock {
            val project = project()
            preparing.remove(project, fix.id)
            askedMeanwhile.remove(project)
        }

    private fun project(): UUID = TenantContext.get()?.projectId ?: Tenant.NO_PROJECT
}
