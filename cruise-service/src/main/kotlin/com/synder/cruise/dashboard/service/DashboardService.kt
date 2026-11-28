package com.synder.cruise.dashboard.service

import com.synder.cruise.dashboard.dto.DashboardConnections
import com.synder.cruise.dashboard.dto.DashboardNow
import com.synder.cruise.dashboard.dto.DashboardOverTime
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.LinkState
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.repository.DeliveryPhaseTimingRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRow
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.TaskOwner
import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.tenancy.TenantContext
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.springframework.stereotype.Service

/**
 * The Dashboard, in three parts the page asks for apart, so the quick ones are not held up by the slow one: the "now" of
 * the unfinished tasks ([now]), the connections ([connections]) and a period's numbers ([overTime]). Today's activity is
 * the audit log's own (`/api/audit`).
 */
@Service
class DashboardService(
    private val deliveryTaskRepository: DeliveryTaskRepository,
    private val phaseTimings: DeliveryPhaseTimingRepository,
    private val integrationHealth: IntegrationHealth,
    /** Tasks' links: a task whose GitHub issue went away needs a person. Null only in tests that build this by hand. */
    private val taskLinks: TaskLinkRepository? = null,
    /** Whether the organization has QA ([QaFeature]); null only in tests that build this by hand, which have QA. */
    private val qa: QaFeature? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** The last connection states per project and kind of viewer, with when they were checked. */
    private val checked = ConcurrentHashMap<String, DashboardConnections>()

    /** The counts of the unfinished tasks and the ones a person has to act on; [viewer] says which are "mine". */
    fun now(viewer: TaskOwner): DashboardNow {
        val active = deliveryTaskRepository.findRowsByPhaseNot(DeliveryPhase.DONE)
        val gone = issueGone(active)
        val waitingIds =
            active
                .filter { it.phaseStatus == PhaseStatus.WAITING_APPROVAL || it.phaseStatus == PhaseStatus.FAILED || it.id in gone }
                .mapNotNull { it.id }
        val timings = if (waitingIds.isEmpty()) emptyList() else phaseTimings.findByTaskIdIn(waitingIds)
        return DashboardAggregator.now(active, timings, gone, viewer)
    }

    /**
     * Whether each connection works, and why not. Checking them means asking every outside service in turn, so one answer
     * serves every Dashboard of the project for [CONNECTIONS_FRESH_FOR]; a manager's carries more reasons and is kept apart.
     */
    fun connections(isManager: Boolean): DashboardConnections {
        val key = "${TenantContext.cacheScope()}|$isManager"
        val now = clock.instant()
        checked[key]?.takeIf { Duration.between(it.checkedAt, now) < CONNECTIONS_FRESH_FOR }?.let { return it }
        val states = integrationHealth.states(detailed = isManager)
        val answer =
            DashboardConnections(
                integrations = states.mapValues { (_, state) -> if (state.up) "UP" else "DOWN" },
                integrationProblems = states.mapNotNull { (name, state) -> state.reason?.takeUnless { state.up }?.let { name to it } }.toMap(),
                checkedAt = now,
            )
        checked[key] = answer
        return answer
    }

    /** The tasks started and done [from]–[to] (both included, UTC), by week or by month, and where their time went. */
    fun overTime(
        from: LocalDate,
        to: LocalDate,
    ): DashboardOverTime {
        val start = from.atStartOfDay(ZoneOffset.UTC).toInstant()
        val until = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()
        val done = deliveryTaskRepository.findRowsByCompletedAtGreaterThanEqualAndCompletedAtLessThan(start, until)
        val started = deliveryTaskRepository.findRowsByStartedAtGreaterThanEqualAndStartedAtLessThan(start, until)
        val doneIds = done.mapNotNull { it.id }
        val timings = if (doneIds.isEmpty()) emptyList() else phaseTimings.findByTaskIdIn(doneIds)
        // An organization without QA has no QA phase: the longest phases name the phases it has.
        val phases = DeliveryPhase.entries.filter { qa?.enabled() != false || !it.isQaPhase }
        return DashboardAggregator.overTime(from, to, today(), started, done, timings, phases)
    }

    /** Today in UTC — the day the period's buckets and the Delivery list's `completed` filter count by. */
    fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)

    /**
     * The tasks of [active] whose primary GitHub issue was closed or deleted when last read — not by one of their own pull
     * requests merging, which is the work landing. Only the few with such a link are loaded whole, for their pull requests.
     */
    private fun issueGone(active: List<DeliveryTaskRow>): Set<UUID> {
        val links = taskLinks ?: return emptySet()
        val ids = active.filter { it.tracker == TaskTracker.GITHUB }.mapNotNull { it.id }
        if (ids.isEmpty()) return emptySet()
        val closed =
            links
                .findByTaskIdIn(ids)
                .filter { it.primary && it.state != LinkState.OPEN }
                .map { it.taskId }
                .toSet()
        if (closed.isEmpty()) return emptySet()
        return deliveryTaskRepository
            .findAllById(closed)
            .filter { task -> task.repoTargets.none { it.prState.equals("MERGED", ignoreCase = true) } }
            .mapNotNull { it.id }
            .toSet()
    }

    companion object {
        /** How long one check of the connections answers the Dashboard. */
        val CONNECTIONS_FRESH_FOR: Duration = Duration.ofMinutes(1)

        /** The longest period "Over time" counts: five years of months. */
        const val LONGEST_PERIOD_YEARS = 5L
    }
}
