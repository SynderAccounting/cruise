package com.synder.cruise.tenancy

import java.time.Duration
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A background pass over every ACTIVE organization, the organizations side by side: each organization's live projects one
 * after another, as [Tenancy.forEachActiveProject] goes through them, on a thread of a pool of at most [parallelism] —
 * daemons named `{work}-N`, idle ones let go after a minute.
 *
 * A round ([runRound]) hands out the organizations whose pass of the round before has ended; one whose pass is still under
 * way is not handed out again, and the log says so. So an organization whose GitHub is slow holds up its own passes only: the
 * others are checked in this round as soon as a thread is free, and in the next as often as before. A project whose turn
 * fails is logged and its organization's next project goes on; one archived since the round began, or whose organization
 * stopped being ACTIVE, is skipped.
 */
class OrganizationPasses(
    private val work: String,
    private val tenancy: Tenancy,
    parallelism: Int,
) {
    private val threads = AtomicInteger()

    private val pool =
        ThreadPoolExecutor(parallelism, parallelism, 1, TimeUnit.MINUTES, LinkedBlockingQueue()) { runnable ->
            Thread(runnable, "$work-${threads.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    private val lock = ReentrantLock()
    private val passEnded = lock.newCondition()

    /** The organizations whose pass is under way or waiting for a thread. */
    private val underWay = mutableSetOf<UUID>()

    /** Hands out a pass of [block] for every organization whose last one has ended: once per live project, as that project. */
    fun runRound(block: (Tenant) -> Unit) {
        val tenants =
            try {
                tenancy.liveProjects()
            } catch (e: Exception) {
                logger.warn(e) { "$work: could not list the projects: ${e.message}" }
                return
            }
        tenants.groupBy { it.orgId }.forEach { (orgId, projects) -> handOut(orgId, projects, block) }
    }

    private fun handOut(
        orgId: UUID,
        projects: List<Tenant>,
        block: (Tenant) -> Unit,
    ) {
        if (!lock.withLock { underWay.add(orgId) }) {
            logger.info { "$work: organization $orgId's pass of the round before is still under way — not started again" }
            return
        }
        try {
            pool.execute { passOf(orgId, projects, block) }
        } catch (e: RejectedExecutionException) {
            ended(orgId)
            logger.warn { "$work: organization $orgId's pass was not started: ${e.message}" }
        }
    }

    private fun passOf(
        orgId: UUID,
        projects: List<Tenant>,
        block: (Tenant) -> Unit,
    ) {
        try {
            tenancy.forEachActiveProject(work, projects) { tenant ->
                if (tenancy.isLive(tenant)) {
                    block(tenant)
                } else {
                    logger.debug { "$work: skipped project ${tenant.projectId}, no longer live" }
                }
            }
        } finally {
            ended(orgId)
        }
    }

    private fun ended(orgId: UUID) =
        lock.withLock {
            underWay.remove(orgId)
            passEnded.signalAll()
        }

    /** Waits up to [timeout] until no pass is under way; whether none is. For a caller that needs a round over: a test. */
    fun awaitIdle(timeout: Duration): Boolean =
        lock.withLock {
            var left = timeout.toNanos()
            while (underWay.isNotEmpty() && left > 0) left = passEnded.awaitNanos(left)
            underWay.isEmpty()
        }

    /** Hands out no more passes; the ones under way are not interrupted. The threads are daemons, so they hold up no exit. */
    fun shutDown() {
        pool.shutdown()
    }
}
