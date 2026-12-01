package com.synder.cruise.tenancy

import com.synder.cruise.delivery.execution.PhaseExecutionStartupSweep
import com.synder.cruise.delivery.service.ChatStartupReconciler
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.DeliveryStartupReconciler
import com.synder.cruise.delivery.service.WorkspaceJanitor
import com.synder.cruise.sources.collector.service.SourceCollectorService
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

/**
 * What the portal does once it is up, in the order it always did it, now once per live project: the workspace janitor
 * (1), the chat turns a restart cut off (3), the sweep of runs a restart orphaned (5), the task reconciler (10), the
 * bug-fix reconciler (20), and the source collector's recovery (30), whose hourly sweep then goes through the projects
 * too. One project's failure is logged and the next goes on, so no customer's broken state can fail the portal's start.
 *
 * The six passes above share one listing of the projects — done once, by whichever of them runs first (always
 * [cleanWorkspaces] in the portal, by its [Order]) — rather than one each. A failure to list them is not caught here: it
 * fails the start exactly as it did before these passes went project by project. The hourly sweep [recoverSources]
 * registers is not one of the six: it outlives startup, so each hour it lists the projects fresh, like the Quartz jobs.
 */
@Component
class TenantStartup(
    private val tenancy: Tenancy,
    private val janitor: WorkspaceJanitor,
    private val executionSweep: PhaseExecutionStartupSweep,
    private val reconciler: DeliveryStartupReconciler,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val sourceCollectorService: SourceCollectorService,
    private val chatReconciler: ChatStartupReconciler,
) {
    private var liveProjects: List<Tenant>? = null

    /** The one list every pass shares, listed on the first call and cached from then on. */
    private fun projects(): List<Tenant> = liveProjects ?: tenancy.liveProjects().also { liveProjects = it }

    @Order(1)
    @EventListener(ApplicationReadyEvent::class)
    fun cleanWorkspaces() = tenancy.forEachActiveProject("workspace janitor", projects()) { janitor.onStartup() }

    @Order(3)
    @EventListener(ApplicationReadyEvent::class)
    fun failCutOffChatTurns() = tenancy.forEachActiveProject("chat turns reconcile", projects()) { chatReconciler.reconcileOnStartup() }

    @Order(5)
    @EventListener(ApplicationReadyEvent::class)
    fun abandonOrphanedRuns() = tenancy.forEachActiveProject("execution sweep", projects()) { executionSweep.sweepOrphanedExecutions() }

    @Order(10)
    @EventListener(ApplicationReadyEvent::class)
    fun reconcileTasks() = tenancy.forEachActiveProject("startup reconcile", projects()) { reconciler.reconcileOnStartup() }

    @Order(20)
    @EventListener(ApplicationReadyEvent::class)
    fun reconcileBugFixes() = tenancy.forEachActiveProject("bug-fix reconcile", projects()) { deliveryQaBugfixService.reconcileOnStartup() }

    @Order(30)
    @EventListener(ApplicationReadyEvent::class)
    fun recoverSources() {
        tenancy.forEachActiveProject("sources recovery", projects()) { sourceCollectorService.recover() }
        // The hourly sweep this registers outlives startup and keeps running for as long as the portal does, so it lists
        // the projects fresh each time, like the Quartz jobs — not the one list the six startup passes above share.
        sourceCollectorService.sweepEvery { tenancy.forEachActiveProject("sources sweep") { sourceCollectorService.sweepQuietly() } }
    }
}
