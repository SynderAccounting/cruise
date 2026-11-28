package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.tenancy.Tenant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.stereotype.Component

/**
 * Whose turn it is to go first in the queue job. The job starts at most one queued task per project on a tick, while
 * sessions are free; going in the same order every tick, the oldest project would take every slot that frees up. So each
 * tick starts one project further along the list, and every project gets the first free slot in turn. Kept here, a
 * singleton, because Quartz makes a new [QueueJob] for every run.
 *
 * Fair by organization first: an organization with five projects would otherwise get five chances a tick to
 * another's one. The projects are grouped by organization — in the order of each one's oldest project — and the
 * organizations take turns going first, one further along each tick; inside each, its projects take turns the same way,
 * on a turn of the organization's own. Then the organizations' projects are dealt out in rounds — the first organization's
 * first, the second's first, the first's second … — so each organization's first project comes before any organization's
 * second, and a single organization's order is exactly the rotation the job always had.
 */
@Component
class QueueTurns {
    /** Which organization goes first. */
    private val organizationTurn = AtomicInteger()

    /** Which project goes first inside each organization. */
    private val projectTurns = ConcurrentHashMap<UUID, AtomicInteger>()

    /** [tenants] in this tick's order. */
    fun next(tenants: List<Tenant>): List<Tenant> {
        val byOrganization = tenants.groupBy { it.orgId }
        // An organization that has left the list starts its projects' turns over when it comes back.
        projectTurns.keys.retainAll(byOrganization.keys)
        val rows =
            rotated(byOrganization.keys.toList(), organizationTurn).map { organization ->
                rotated(byOrganization.getValue(organization), projectTurns.computeIfAbsent(organization) { AtomicInteger() })
            }
        val rounds = rows.maxOfOrNull { it.size } ?: 0
        return (0 until rounds).flatMap { round -> rows.mapNotNull { it.getOrNull(round) } }
    }

    /** [items] from the one whose [turn] it is, round to the one before it; the turn moves on only where there is a choice. */
    private fun <T> rotated(
        items: List<T>,
        turn: AtomicInteger,
    ): List<T> {
        if (items.size < 2) return items
        val first = Math.floorMod(turn.getAndIncrement(), items.size)
        return items.drop(first) + items.take(first)
    }
}
