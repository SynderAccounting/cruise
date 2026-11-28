package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Two locks per main clone on this box, named by its canonical path.
 *
 * The clone's lock ([withLock]) covers git work that changes it: preparing a session's worktree (a fetch, a worktree
 * added) and the scheduled refresh (fetch, checkout, hard reset). Phase starts are prepared side by side, so two on the
 * same repository, or one and the refresh, would otherwise run git in the same clone at once.
 *
 * The node_modules lock ([withNodeModulesLock]) covers the npm install in the clone and a fresh worktree being warmed
 * from that tree, which waits a limited time ([tryWithNodeModulesLock]). It is separate on purpose: an install takes
 * minutes when the lockfile changed, and holding the clone's lock through it would stall every phase start of the repo.
 *
 * A process-wide object, not a bean: the clone is one directory on this box, whoever holds the manager that touches it.
 */
internal object RepoLocks {
    private val clones = ConcurrentHashMap<String, ReentrantLock>()
    private val nodeModules = ConcurrentHashMap<String, ReentrantLock>()

    fun <T> withLock(
        clone: File,
        block: () -> T,
    ): T = lockOf(clones, clone).withLock(block)

    fun <T> withNodeModulesLock(
        clone: File,
        block: () -> T,
    ): T = lockOf(nodeModules, clone).withLock(block)

    /** Runs [block] under [clone]'s node_modules lock if free within [wait]; false, without running it, if not. */
    fun tryWithNodeModulesLock(
        clone: File,
        wait: Duration,
        block: () -> Unit,
    ): Boolean {
        val lock = lockOf(nodeModules, clone)
        if (!lock.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS)) return false
        try {
            block()
        } finally {
            lock.unlock()
        }
        return true
    }

    private fun lockOf(
        locks: ConcurrentHashMap<String, ReentrantLock>,
        clone: File,
    ): ReentrantLock = locks.computeIfAbsent(clone.canonicalPath) { ReentrantLock() }
}
