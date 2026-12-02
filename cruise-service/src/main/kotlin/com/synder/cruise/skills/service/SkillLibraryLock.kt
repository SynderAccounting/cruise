package com.synder.cruise.skills.service

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * One change of an organization's skills at a time — an install, an update, a choice of projects, a removal, and the read a
 * preview makes: another one meanwhile is refused ([SkillRefusal.busy]), not queued.
 *
 * Whoever lets go of the lock sweeps the organization's library first ([RevisionJanitor]): after every change, and when a
 * run that held some of its files closes ([sweepWhenFree]). A sweep asked for while a change holds the lock is left to
 * that change, which sweeps as it lets go — and once more if the ask came after its own sweep.
 */
@Component
class SkillLibraryLock(
    private val revisionJanitor: RevisionJanitor,
) {
    private val locks = ConcurrentHashMap<UUID, ReentrantLock>()

    /** The organizations a sweep was asked for since their lock was last let go. */
    private val asked = ConcurrentHashMap.newKeySet<UUID>()

    /** [work] while no other change of [orgId]'s skills runs; refused when one does. */
    fun <T> locked(
        orgId: UUID,
        work: () -> T,
    ): T {
        val lock = lockOf(orgId)
        if (!lock.tryLock()) throw SkillRefusal.busy()
        try {
            return work()
        } finally {
            letGo(orgId, lock)
        }
    }

    /**
     * Sweeps [orgId]'s library now when no change holds its lock, after [first] — work that must not meet a change, done only
     * then — or leaves the sweep to the change that holds it. Never throws.
     */
    fun sweepWhenFree(
        orgId: UUID,
        first: () -> Unit = {},
    ) {
        asked += orgId
        val lock = lockOf(orgId)
        if (!lock.tryLock()) return
        try {
            first()
        } catch (e: Exception) {
            logger.warn { "Before a sweep of the library of skills of organization $orgId: ${e.message}" }
        } finally {
            letGo(orgId, lock)
        }
    }

    /**
     * Sweeps [orgId]'s library, lets go of [lock], deletes what was swept, and sweeps again for an ask that came meanwhile.
     * A hold within a hold of the same thread only lets go: the outer one sweeps once its change is whole.
     */
    private fun letGo(
        orgId: UUID,
        lock: ReentrantLock,
    ) {
        if (lock.holdCount > 1) {
            lock.unlock()
            return
        }
        var held = true
        while (held) {
            val aside =
                try {
                    asked -= orgId
                    revisionJanitor.putAside(orgId)
                } finally {
                    lock.unlock()
                }
            revisionJanitor.delete(aside)
            held = orgId in asked && lock.tryLock()
        }
    }

    private fun lockOf(orgId: UUID): ReentrantLock = locks.computeIfAbsent(orgId) { ReentrantLock() }
}
