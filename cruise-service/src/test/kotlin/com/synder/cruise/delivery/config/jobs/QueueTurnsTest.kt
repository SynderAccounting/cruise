package com.synder.cruise.delivery.config.jobs

import com.synder.cruise.tenancy.Tenant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The queue job's order (session limits): fair by organization first — the organizations take turns going first, each one's
 * projects take turns inside it, and the projects are dealt out a round at a time — while a single organization keeps the
 * rotation the job always had.
 */
class QueueTurnsTest {
    private fun organization(
        name: String,
        projects: Int,
    ): List<Tenant> {
        val orgId = UUID.randomUUID()
        return (1..projects).map { Tenant(orgId, UUID.randomUUID(), "$name-$it") }
    }

    private fun names(tenants: List<Tenant>) = tenants.map { it.storageKey }

    /** The unfair order, for comparison: one turn over every project, whatever its organization. */
    private class OldTurns {
        private var turn = 0

        fun <T> next(items: List<T>): List<T> {
            if (items.size < 2) return items
            val first = Math.floorMod(turn++, items.size)
            return items.drop(first) + items.take(first)
        }
    }

    @Test
    fun `one organization's projects go in exactly the order they always went`() {
        for (size in 1..4) {
            val projects = organization("acme", size)
            val turns = QueueTurns()
            val old = OldTurns()

            repeat(9) { tick ->
                assertThat(turns.next(projects)).describedAs("$size projects, tick $tick").isEqualTo(old.next(projects))
            }
        }
    }

    @Test
    fun `two organizations take turns going first, each project in its round, each organization's projects in turn`() {
        val acme = organization("a", 3)
        val globex = organization("b", 2)
        // Oldest first, as the live projects are listed: the organizations' projects mixed.
        val listed = listOf(acme[0], globex[0], acme[1], acme[2], globex[1])
        val turns = QueueTurns()

        val ticks = (1..4).map { names(turns.next(listed)) }

        assertThat(ticks).containsExactly(
            listOf("a-1", "b-1", "a-2", "b-2", "a-3"),
            listOf("b-2", "a-2", "b-1", "a-3", "a-1"),
            listOf("a-3", "b-1", "a-1", "b-2", "a-2"),
            listOf("b-2", "a-1", "b-1", "a-2", "a-3"),
        )
    }

    /** An organization with one project is never behind every project of one with many. */
    @Test
    fun `an organization with one project goes first or second on every tick`() {
        val many = organization("many", 5)
        val one = organization("one", 1)
        val turns = QueueTurns()

        repeat(10) {
            val order = turns.next(many + one)
            assertThat(order.indexOf(one.single())).isLessThan(2)
            assertThat(order).containsExactlyInAnyOrderElementsOf(many + one)
        }
    }
}
