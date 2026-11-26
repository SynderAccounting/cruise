package com.synder.cruise.delivery.github

import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.springframework.stereotype.Component

/**
 * One intake at a time per project: the scheduled sync and a person's Sync sources, the Jira intake and the
 * GitHub one, each decide "is this work a task already" and then make one — run side by side, both would make it. Held in
 * the portal's process, which is one; `task_links`' uniqueness is what still stops a second link of an item.
 */
@Component
class IntakeLock {
    private val locks = ConcurrentHashMap<UUID, ReentrantLock>()

    /** Runs [block] holding the open project's intake lock; with no project open, as it is. */
    fun <T> forProject(block: () -> T): T {
        val projectId = TenantContext.get()?.projectId ?: return block()
        return locks.computeIfAbsent(projectId) { ReentrantLock() }.withLock(block)
    }

    /**
     * Runs [block] holding the open project's intake lock when it is free, and says whether it ran: work that must not wait
     * for another intake (the GitHub App's webhook) tries again later instead.
     */
    fun tryForProject(block: () -> Unit): Boolean {
        val projectId = TenantContext.get()?.projectId ?: return block().let { true }
        val lock = locks.computeIfAbsent(projectId) { ReentrantLock() }
        if (!lock.tryLock()) return false
        try {
            block()
        } finally {
            lock.unlock()
        }
        return true
    }
}
